package id.neravoxa.erp.eam.ops;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.notification.ErpNotificationService;
import id.neravoxa.erp.core.notification.ErpNotificationService.Notice;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Pemantauan kondisi mesin (padanan IFS "Measurement" + "Condition Based Maintenance") — tabel {@code 28_work_permit_condition.sql},
 * SQL native.
 *
 * <pre>
 *   Titik     : per aset — parameter (getaran, suhu, tekanan, arus, ketebalan, analisis oli, lainnya), satuan, batas waspada
 *               & alarm bawah/atas, interval pembacaan (hari), WO otomatis saat alarm (prioritas).
 *   Pembacaan : status dievaluasi saat dicatat: Alarm bila ≤ alarm bawah atau ≥ alarm atas; Warning bila ≤ waspada bawah
 *               atau ≥ waspada atas; selain itu Normal.
 *   Alarm     : bila titik memakai WO otomatis, pembacaan itu yang terbaru, dan belum ada WO terbuka dari titik itu → WO
 *               korektif (tenggat: mendesak hari ini, tinggi +1 hari, sedang +3 hari) + notifikasi condition_alarm ke
 *               pemegang hak ubah pemeliharaan.
 * </pre>
 */
@Service
public class ErpConditionService {

    static final List<String> PARAMETERS = List.of("Vibration", "Temperature", "Pressure", "Current", "Thickness", "OilAnalysis", "Other");
    static final List<String> PRIORITIES = List.of("MEDIUM", "HIGH", "URGENT");
    static final List<String> FILTERS = List.of("Alarm", "Warning", "Normal", "NoReading", "Overdue", "Inactive");
    private static final String NOW_UTC = "(now() AT TIME ZONE 'UTC')";
    private static final DateTimeFormatter SHORT = DateTimeFormatter.ofPattern("d MMM yyyy HH.mm", Locale.forLanguageTag("id-ID"));
    private static final String MODULE = "ga_maintenance";

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpGaWorkOrderService workOrders;
    private final ErpNotificationService notifications;

    public ErpConditionService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpGaWorkOrderService workOrders,
                               ErpNotificationService notifications) {
        this.jdbc = jdbc;
        this.workOrders = workOrders;
        this.notifications = notifications;
    }

    // ───────────────────────────── helper ─────────────────────────────

    private static Map<String, Object> p(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    static String plain(BigDecimal v) {
        if (v == null) {
            return null;
        }
        BigDecimal s = v.stripTrailingZeros();
        return (s.scale() < 0 ? s.setScale(0) : s).toPlainString();
    }

    private static BigDecimal dec(Object v) {
        return v == null ? null : new BigDecimal(String.valueOf(v));
    }

    /** Status pembacaan terhadap batas (batas kosong diabaikan; batas termasuk). */
    static String evaluate(BigDecimal v, BigDecimal warningLow, BigDecimal warningHigh, BigDecimal alarmLow, BigDecimal alarmHigh) {
        if ((alarmHigh != null && v.compareTo(alarmHigh) >= 0) || (alarmLow != null && v.compareTo(alarmLow) <= 0)) {
            return "Alarm";
        }
        if ((warningHigh != null && v.compareTo(warningHigh) >= 0) || (warningLow != null && v.compareTo(warningLow) <= 0)) {
            return "Warning";
        }
        return "Normal";
    }

    private static String text(JsonNode n, String field, int max, String label) {
        JsonNode v = n == null ? null : n.get(field);
        if (v == null || v.isNull()) {
            return null;
        }
        String s = v.asText("").trim();
        if (s.isEmpty()) {
            return null;
        }
        if (s.length() > max) {
            throw ErpException.business(label + " maksimal " + max + " karakter.");
        }
        return s;
    }

    private static BigDecimal optNumber(JsonNode n, String field, String label) {
        JsonNode v = n == null ? null : n.get(field);
        if (v == null || v.isNull() || (v.isTextual() && v.asText().isBlank())) {
            return null;
        }
        try {
            return v.isNumber() ? v.decimalValue() : new BigDecimal(v.asText().trim().replace(',', '.'));
        } catch (NumberFormatException e) {
            throw ErpException.business(label + " harus berupa angka.");
        }
    }

    // ───────────────────────────── titik pemantauan ─────────────────────────────

    private static final String COLUMNS = "cp.id, cp.asset_id, a.code AS asset_code, a.name AS asset_name, cp.name, cp.parameter, cp.unit, "
            + "cp.warning_low, cp.warning_high, cp.alarm_low, cp.alarm_high, cp.interval_days, cp.auto_work_order, cp.wo_priority, "
            + "cp.is_active, cp.notes, lr.value AS last_value, lr.status AS last_status, "
            + ErpWorkPermitService.iso("lr.reading_at") + " AS last_at, "
            + "CASE WHEN cp.interval_days IS NOT NULL AND lr.reading_at IS NOT NULL THEN "
            + ErpWorkPermitService.iso("lr.reading_at + make_interval(days => cp.interval_days)") + " END AS next_due, "
            + "(cp.is_active AND cp.interval_days IS NOT NULL AND lr.reading_at IS NOT NULL "
            + "AND lr.reading_at + make_interval(days => cp.interval_days) < " + NOW_UTC + ") AS overdue, "
            + "(SELECT count(*) FROM ga_condition_readings r WHERE r.point_id = cp.id) AS reading_count, "
            + "ow.id AS wo_id, ow.code AS wo_code, ow.status AS wo_status";
    private static final String FROM = " FROM ga_condition_points cp JOIN ga_assets a ON a.id = cp.asset_id "
            + "LEFT JOIN LATERAL (SELECT r.value, r.status, r.reading_at FROM ga_condition_readings r WHERE r.point_id = cp.id "
            + "ORDER BY r.reading_at DESC, r.created_at DESC LIMIT 1) lr ON TRUE "
            + "LEFT JOIN LATERAL (SELECT w.id, w.code, w.status FROM ga_condition_readings r JOIN ga_work_orders w ON w.id = r.work_order_id "
            + "WHERE r.point_id = cp.id AND w.status IN ('OPEN', 'ASSIGNED', 'IN_PROGRESS') ORDER BY r.reading_at DESC LIMIT 1) ow ON TRUE";

    private static Map<String, Object> pointJson(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id"));
        m.put("assetId", r.get("asset_id"));
        m.put("assetCode", r.get("asset_code"));
        m.put("assetName", r.get("asset_name"));
        m.put("name", r.get("name"));
        m.put("parameter", r.get("parameter"));
        m.put("unit", r.get("unit"));
        m.put("warningLow", r.get("warning_low"));
        m.put("warningHigh", r.get("warning_high"));
        m.put("alarmLow", r.get("alarm_low"));
        m.put("alarmHigh", r.get("alarm_high"));
        m.put("intervalDays", r.get("interval_days"));
        m.put("autoWorkOrder", r.get("auto_work_order"));
        m.put("woPriority", r.get("wo_priority"));
        m.put("isActive", r.get("is_active"));
        m.put("notes", r.get("notes"));
        m.put("lastValue", r.get("last_value"));
        m.put("lastStatus", r.get("last_status"));
        m.put("lastAt", r.get("last_at"));
        m.put("nextDue", r.get("next_due"));
        m.put("overdue", Boolean.TRUE.equals(r.get("overdue")));
        m.put("readingCount", ((Number) r.get("reading_count")).intValue());
        m.put("openWorkOrder", r.get("wo_id") == null ? null
                : Map.of("id", r.get("wo_id"), "code", r.get("wo_code"), "status", r.get("wo_status")));
        return m;
    }

    /**
     * GET /condition/points — query: status (Alarm|Warning|Normal|NoReading|Overdue|Inactive), assetId, search, page, limit →
     * {@code { data (dengan tren 12 pembacaan terakhir), total, page, limit, summary }}. Ringkasan (titik aktif) tidak mengikuti
     * filter status.
     */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 25, 200);
        List<String> where = new ArrayList<>();
        Map<String, Object> params = new HashMap<>();
        String assetId = ListQuery.str(query, "assetId");
        if (assetId != null) {
            where.add("cp.asset_id = :asset");
            params.put("asset", assetId);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.add("(lower(cp.name) LIKE :q OR lower(a.name) LIKE :q OR lower(a.code) LIKE :q)");
            params.put("q", "%" + search.toLowerCase(Locale.ROOT) + "%");
        }
        String base = where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where);
        Map<String, Object> s = jdbc.queryForMap("SELECT "
                + "count(*) FILTER (WHERE cp.is_active AND lr.status = 'Alarm') AS alarm, "
                + "count(*) FILTER (WHERE cp.is_active AND lr.status = 'Warning') AS warning, "
                + "count(*) FILTER (WHERE cp.is_active AND lr.status = 'Normal') AS normal, "
                + "count(*) FILTER (WHERE cp.is_active AND lr.status IS NULL) AS no_reading, "
                + "count(*) FILTER (WHERE cp.is_active AND cp.interval_days IS NOT NULL AND lr.reading_at IS NOT NULL "
                + "AND lr.reading_at + make_interval(days => cp.interval_days) < " + NOW_UTC + ") AS overdue" + FROM + base, params);
        Map<String, Object> summary = new LinkedHashMap<>();
        for (String k : List.of("alarm", "warning", "normal", "no_reading", "overdue")) {
            summary.put("no_reading".equals(k) ? "noReading" : k, ((Number) s.get(k)).intValue());
        }
        String status = ListQuery.str(query, "status");
        if (status != null) {
            if (!FILTERS.contains(status)) {
                throw ErpException.business("Status kondisi tidak dikenal.");
            }
            where.add(switch (status) {
                case "NoReading" -> "cp.is_active AND lr.status IS NULL";
                case "Overdue" -> "cp.is_active AND cp.interval_days IS NOT NULL AND lr.reading_at IS NOT NULL "
                        + "AND lr.reading_at + make_interval(days => cp.interval_days) < " + NOW_UTC;
                case "Inactive" -> "NOT cp.is_active";
                default -> "cp.is_active AND lr.status = '" + status + "'";
            });
        }
        String filtered = where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where);
        long total = jdbc.queryForObject("SELECT count(*)" + FROM + filtered, params, Long.class);
        params.put("limit", paging.limit());
        params.put("offset", paging.skip());
        List<Map<String, Object>> data = new ArrayList<>(jdbc.queryForList("SELECT " + COLUMNS + FROM + filtered
                + " ORDER BY CASE WHEN NOT cp.is_active THEN 5 WHEN lr.status = 'Alarm' THEN 0 WHEN lr.status = 'Warning' THEN 1 "
                + "WHEN lr.status IS NULL THEN 3 ELSE 2 END, a.code, cp.name LIMIT :limit OFFSET :offset", params)
                .stream().map(ErpConditionService::pointJson).toList());
        if (!data.isEmpty()) {
            Map<String, List<Map<String, Object>>> trends = new HashMap<>();
            for (Map<String, Object> t : jdbc.queryForList("SELECT x.point_id, x.value, x.status, " + ErpWorkPermitService.iso("x.reading_at")
                    + " AS at FROM (SELECT r.point_id, r.value, r.status, r.reading_at, row_number() OVER (PARTITION BY r.point_id "
                    + "ORDER BY r.reading_at DESC, r.created_at DESC) AS rn FROM ga_condition_readings r WHERE r.point_id IN (:ids)) x "
                    + "WHERE x.rn <= 12 ORDER BY x.point_id, x.reading_at", p("ids", data.stream().map(d -> d.get("id")).toList()))) {
                trends.computeIfAbsent((String) t.get("point_id"), k -> new ArrayList<>())
                        .add(Map.of("value", t.get("value"), "status", t.get("status"), "at", t.get("at")));
            }
            data.forEach(d -> d.put("trend", trends.getOrDefault((String) d.get("id"), List.of())));
        }
        Map<String, Object> out = new LinkedHashMap<>(ListQuery.result(data, total, paging));
        out.put("summary", summary);
        return out;
    }

    /** GET /condition/points/{id} — titik + 200 pembacaan terakhir (terbaru dulu). */
    @ErpTx(readOnly = true)
    public Map<String, Object> get(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + " WHERE cp.id = :id", p("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Titik pemantauan tidak ditemukan.");
        }
        Map<String, Object> out = pointJson(rows.get(0));
        out.put("readings", jdbc.queryForList("SELECT r.id, r.value, r.status, r.notes, " + ErpWorkPermitService.iso("r.reading_at")
                        + " AS reading_at, r.work_order_id, w.code AS wo_code, w.status AS wo_status, coalesce(u.full_name, u.username) AS by_name "
                        + "FROM ga_condition_readings r LEFT JOIN ga_work_orders w ON w.id = r.work_order_id LEFT JOIN users u ON u.id = r.created_by_id "
                        + "WHERE r.point_id = :id ORDER BY r.reading_at DESC, r.created_at DESC LIMIT 200", p("id", id)).stream()
                .map(r -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", r.get("id"));
                    m.put("value", r.get("value"));
                    m.put("status", r.get("status"));
                    m.put("notes", r.get("notes"));
                    m.put("readingAt", r.get("reading_at"));
                    m.put("workOrderId", r.get("work_order_id"));
                    m.put("workOrderCode", r.get("wo_code"));
                    m.put("workOrderStatus", r.get("wo_status"));
                    m.put("createdByName", r.get("by_name"));
                    return m;
                }).toList());
        return out;
    }

    private record PointInput(String assetId, String name, String parameter, String unit, BigDecimal warningLow, BigDecimal warningHigh,
                              BigDecimal alarmLow, BigDecimal alarmHigh, Integer intervalDays, boolean autoWorkOrder, String woPriority,
                              boolean active, String notes) {
    }

    private PointInput pointInput(JsonNode b) {
        if (b == null || !b.isObject()) {
            throw ErpException.business("Data titik pemantauan tidak valid.");
        }
        String assetId = text(b, "assetId", 64, "Aset");
        if (assetId == null) {
            throw ErpException.business("Aset wajib dipilih.");
        }
        if (jdbc.queryForList("SELECT id FROM ga_assets WHERE id = :id", p("id", assetId)).isEmpty()) {
            throw ErpException.business("Aset tidak ditemukan.");
        }
        String name = text(b, "name", 120, "Nama titik");
        if (name == null) {
            throw ErpException.business("Nama titik pemantauan wajib diisi.");
        }
        String parameter = text(b, "parameter", 20, "Parameter");
        if (parameter == null || !PARAMETERS.contains(parameter)) {
            throw ErpException.business("Parameter pemantauan tidak dikenal.");
        }
        String unit = text(b, "unit", 20, "Satuan");
        if (unit == null) {
            throw ErpException.business("Satuan wajib diisi.");
        }
        BigDecimal wl = optNumber(b, "warningLow", "Batas waspada bawah");
        BigDecimal wh = optNumber(b, "warningHigh", "Batas waspada atas");
        BigDecimal al = optNumber(b, "alarmLow", "Batas alarm bawah");
        BigDecimal ah = optNumber(b, "alarmHigh", "Batas alarm atas");
        if (wl == null && wh == null && al == null && ah == null) {
            throw ErpException.business("Isi minimal satu batas waspada atau alarm.");
        }
        BigDecimal prev = null;
        for (BigDecimal v : new BigDecimal[]{al, wl, wh, ah}) {
            if (v == null) {
                continue;
            }
            if (prev != null && v.compareTo(prev) < 0) {
                throw ErpException.business("Batas harus berurutan: alarm bawah ≤ waspada bawah < waspada atas ≤ alarm atas.");
            }
            prev = v;
        }
        if ((wl != null && wh != null && wl.compareTo(wh) >= 0) || (al != null && ah != null && al.compareTo(ah) >= 0)) {
            throw ErpException.business("Batas harus berurutan: alarm bawah ≤ waspada bawah < waspada atas ≤ alarm atas.");
        }
        Integer interval = null;
        JsonNode iv = b.get("intervalDays");
        if (iv != null && !iv.isNull() && !(iv.isTextual() && iv.asText().isBlank())) {
            if (!(iv.canConvertToInt() || iv.asText().trim().matches("\\d+"))) {
                throw ErpException.business("Interval pembacaan harus bilangan bulat hari.");
            }
            interval = iv.isTextual() ? Integer.parseInt(iv.asText().trim()) : iv.asInt();
            if (interval <= 0 || interval > 366) {
                throw ErpException.business("Interval pembacaan 1–366 hari.");
            }
        }
        String priority = text(b, "woPriority", 10, "Prioritas");
        if (priority == null) {
            priority = "HIGH";
        }
        if (!PRIORITIES.contains(priority)) {
            throw ErpException.business("Prioritas WO otomatis harus MEDIUM, HIGH, atau URGENT.");
        }
        return new PointInput(assetId, name, parameter, unit, wl, wh, al, ah, interval, !b.has("autoWorkOrder") || b.path("autoWorkOrder").asBoolean(true),
                priority, !b.has("isActive") || b.path("isActive").asBoolean(true), text(b, "notes", 500, "Catatan"));
    }

    private static Map<String, Object> pointParams(PointInput in) {
        return p("asset", in.assetId(), "name", in.name(), "param", in.parameter(), "unit", in.unit(), "wl", in.warningLow(),
                "wh", in.warningHigh(), "al", in.alarmLow(), "ah", in.alarmHigh(), "iv", in.intervalDays(), "auto", in.autoWorkOrder(),
                "prio", in.woPriority(), "active", in.active(), "notes", in.notes());
    }

    @ErpTx
    public Map<String, Object> create(JsonNode body, String userId) {
        PointInput in = pointInput(body);
        String id = UUID.randomUUID().toString();
        Map<String, Object> params = pointParams(in);
        params.put("id", id);
        params.put("u", userId);
        jdbc.update("INSERT INTO ga_condition_points (id, asset_id, name, parameter, unit, warning_low, warning_high, alarm_low, alarm_high, "
                + "interval_days, auto_work_order, wo_priority, is_active, notes, created_by_id, created_at, updated_at) VALUES (:id, :asset, :name, "
                + ":param, :unit, :wl, :wh, :al, :ah, :iv, :auto, :prio, :active, :notes, :u, " + NOW_UTC + ", " + NOW_UTC + ")", params);
        return get(id);
    }

    @ErpTx
    public Map<String, Object> update(String id, JsonNode body) {
        if (jdbc.queryForList("SELECT id FROM ga_condition_points WHERE id = :id FOR UPDATE", p("id", id)).isEmpty()) {
            throw ErpException.notFound("Titik pemantauan tidak ditemukan.");
        }
        PointInput in = pointInput(body);
        Map<String, Object> params = pointParams(in);
        params.put("id", id);
        jdbc.update("UPDATE ga_condition_points SET asset_id = :asset, name = :name, parameter = :param, unit = :unit, warning_low = :wl, "
                + "warning_high = :wh, alarm_low = :al, alarm_high = :ah, interval_days = :iv, auto_work_order = :auto, wo_priority = :prio, "
                + "is_active = :active, notes = :notes, updated_at = " + NOW_UTC + " WHERE id = :id", params);
        return get(id);
    }

    @ErpTx
    public void delete(String id) {
        Long readings = jdbc.queryForObject("SELECT count(*) FROM ga_condition_readings WHERE point_id = :id", p("id", id), Long.class);
        if (readings != null && readings > 0) {
            throw ErpException.business("Titik pemantauan sudah punya pembacaan. Nonaktifkan saja.");
        }
        if (jdbc.update("DELETE FROM ga_condition_points WHERE id = :id", p("id", id)) == 0) {
            throw ErpException.notFound("Titik pemantauan tidak ditemukan.");
        }
    }

    // ───────────────────────────── pembacaan ─────────────────────────────

    /**
     * POST /condition/points/{id}/readings — body {@code { value, readingAt?, notes? }} → {@code { reading, workOrder,
     * existingWorkOrder, point }}.
     */
    @ErpTx
    public Map<String, Object> addReading(String pointId, JsonNode body, String userId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT cp.*, a.code AS asset_code, a.name AS asset_name FROM ga_condition_points cp "
                + "JOIN ga_assets a ON a.id = cp.asset_id WHERE cp.id = :id FOR UPDATE OF cp", p("id", pointId));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Titik pemantauan tidak ditemukan.");
        }
        Map<String, Object> pt = rows.get(0);
        if (!Boolean.TRUE.equals(pt.get("is_active"))) {
            throw ErpException.business("Titik pemantauan nonaktif; aktifkan dulu untuk mencatat pembacaan.");
        }
        BigDecimal value = optNumber(body, "value", "Nilai pembacaan");
        if (value == null) {
            throw ErpException.business("Nilai pembacaan wajib diisi.");
        }
        Instant now = Instant.now();
        Instant at = now;
        String rawAt = text(body, "readingAt", 40, "Waktu pembacaan");
        if (rawAt != null) {
            at = ErpDates.tryInstant(rawAt);
            if (at == null) {
                throw ErpException.business("Waktu pembacaan tidak valid.");
            }
        }
        if (at.isAfter(now.plus(Duration.ofMinutes(5)))) {
            throw ErpException.business("Waktu pembacaan tidak boleh di masa depan.");
        }
        String notes = text(body, "notes", 500, "Catatan");
        String status = evaluate(value, dec(pt.get("warning_low")), dec(pt.get("warning_high")), dec(pt.get("alarm_low")), dec(pt.get("alarm_high")));
        String readingId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO ga_condition_readings (id, point_id, reading_at, value, status, notes, created_by_id, created_at) VALUES "
                + "(:id, :p, " + ErpWorkPermitService.utc("at") + ", :v, :s, :n, :u, " + NOW_UTC + ")",
                p("id", readingId, "p", pointId, "at", at.toString(), "v", value, "s", status, "n", notes, "u", userId));

        Map<String, Object> created = null;
        Map<String, Object> existing = null;
        boolean latest = Boolean.TRUE.equals(jdbc.queryForObject("SELECT NOT EXISTS (SELECT 1 FROM ga_condition_readings WHERE point_id = :p "
                + "AND id <> :id AND reading_at > " + ErpWorkPermitService.utc("at") + ")", p("p", pointId, "id", readingId, "at", at.toString()), Boolean.class));
        if ("Alarm".equals(status) && latest) {
            List<Map<String, Object>> open = jdbc.queryForList("SELECT w.id, w.code FROM ga_condition_readings r JOIN ga_work_orders w "
                    + "ON w.id = r.work_order_id WHERE r.point_id = :p AND w.status IN ('OPEN', 'ASSIGNED', 'IN_PROGRESS') "
                    + "ORDER BY r.reading_at DESC LIMIT 1", p("p", pointId));
            if (!open.isEmpty()) {
                existing = Map.of("id", open.get(0).get("id"), "code", open.get(0).get("code"));
            } else if (Boolean.TRUE.equals(pt.get("auto_work_order"))) {
                created = createWorkOrder(pt, value, at, notes, userId);
                jdbc.update("UPDATE ga_condition_readings SET work_order_id = :wo WHERE id = :id", p("wo", created.get("id"), "id", readingId));
            }
            notifyAlarm(pt, value, created, existing, userId);
        }
        Map<String, Object> reading = new LinkedHashMap<>();
        reading.put("id", readingId);
        reading.put("value", value);
        reading.put("status", status);
        reading.put("readingAt", at.toString());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reading", reading);
        out.put("workOrder", created);
        out.put("existingWorkOrder", existing);
        out.put("point", get(pointId));
        return out;
    }

    private static String limits(Map<String, Object> pt) {
        List<String> parts = new ArrayList<>();
        if (pt.get("alarm_low") != null) {
            parts.add("alarm bawah " + plain(dec(pt.get("alarm_low"))));
        }
        if (pt.get("alarm_high") != null) {
            parts.add("alarm atas " + plain(dec(pt.get("alarm_high"))));
        }
        return String.join(", ", parts) + " " + pt.get("unit");
    }

    private Map<String, Object> createWorkOrder(Map<String, Object> pt, BigDecimal value, Instant at, String notes, String userId) {
        String priority = (String) pt.get("wo_priority");
        Instant due = Instant.now().plus(Duration.ofDays("URGENT".equals(priority) ? 0 : "HIGH".equals(priority) ? 1 : 3));
        String reading = plain(value) + " " + pt.get("unit");
        String title = "Alarm kondisi: " + pt.get("name") + " " + reading;
        if (title.length() > 200) {
            title = title.substring(0, 200);
        }
        String description = "Pembacaan " + reading + " pada " + SHORT.format(at.atZone(ErpDates.businessZone())) + " melewati batas ("
                + limits(pt) + "). Dibuat otomatis dari pemantauan kondisi." + (notes == null ? "" : " Catatan pembacaan: " + notes);
        String component = (String) pt.get("name");
        Map<String, Object> wo = workOrders.create(new ErpGaWorkOrderService.CreateInput((String) pt.get("asset_id"), "CORRECTIVE", title,
                description, component.length() > 200 ? component.substring(0, 200) : component, priority, null, due.toString()), userId);
        return Map.of("id", wo.get("id"), "code", wo.get("code"));
    }

    private void notifyAlarm(Map<String, Object> pt, BigDecimal value, Map<String, Object> created, Map<String, Object> existing, String actorId) {
        String wo = created != null ? " Work order " + created.get("code") + " dibuat."
                : existing != null ? " Work order " + existing.get("code") + " masih terbuka." : "";
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("pointId", pt.get("id"));
        meta.put("assetId", pt.get("asset_id"));
        meta.put("woId", created != null ? created.get("id") : existing != null ? existing.get("id") : null);
        notifications.notifyModule(MODULE, "edit", new Notice("condition_alarm", "Kondisi Mesin Alarm",
                pt.get("asset_name") + " (" + pt.get("asset_code") + "): " + pt.get("name") + " " + plain(value) + " " + pt.get("unit")
                        + " melewati batas alarm (" + limits(pt) + ")." + wo, meta), actorId);
    }

    /** DELETE /condition/readings/{id} — ditolak bila pembacaan sudah membuat work order. */
    @ErpTx
    public void deleteReading(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT r.work_order_id, w.code FROM ga_condition_readings r "
                + "LEFT JOIN ga_work_orders w ON w.id = r.work_order_id WHERE r.id = :id", p("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Pembacaan tidak ditemukan.");
        }
        if (rows.get(0).get("work_order_id") != null) {
            throw ErpException.business("Pembacaan ini sudah membuat work order " + rows.get(0).get("code")
                    + "; batalkan work order-nya bila pembacaan keliru.");
        }
        jdbc.update("DELETE FROM ga_condition_readings WHERE id = :id", p("id", id));
    }
}
