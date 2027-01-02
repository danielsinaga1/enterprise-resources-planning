package id.neravoxa.erp.eam.ops;

import id.neravoxa.erp.core.ErpException;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Aturan izin kerja tanpa akses data: jenis pekerjaan & langkah pengamanan bawaannya, jenis energi isolasi, batas uji gas,
 * dan batas masa berlaku.
 */
final class PermitRules {

    private PermitRules() {
    }

    static final List<String> WORK_TYPES = List.of("HOT_WORK", "CONFINED_SPACE", "ELECTRICAL", "HEIGHT", "EXCAVATION", "GENERAL");
    static final List<String> ENERGY_TYPES = List.of("Electrical", "Mechanical", "Hydraulic", "Pneumatic", "Thermal", "Chemical",
            "Gravity", "Other");
    /** Jenis pekerjaan yang wajib uji gas sebelum terbit/dilanjutkan. */
    static final Set<String> GAS_TYPES = Set.of("HOT_WORK", "CONFINED_SPACE");
    /** Uji gas dianggap masih berlaku sekian jam. */
    static final int GAS_VALID_HOURS = 4;
    /** Masa berlaku izin paling lama (termasuk perpanjangan). */
    static final int MAX_VALID_DAYS = 7;

    static final BigDecimal O2_MIN = new BigDecimal("19.5");
    static final BigDecimal O2_MAX = new BigDecimal("23.5");
    static final BigDecimal LEL_MAX = new BigDecimal("10");
    static final BigDecimal H2S_MAX = new BigDecimal("10");
    static final BigDecimal CO_MAX = new BigDecimal("25");

    /** Langkah bawaan yang selalu ada di setiap izin (work_type = COMMON). */
    static final String COMMON = "COMMON";

    static final Map<String, List<String>> TEMPLATES = templates();

    private static Map<String, List<String>> templates() {
        Map<String, List<String>> m = new LinkedHashMap<>();
        m.put(COMMON, List.of(
                "Seluruh pekerja sudah menerima penjelasan bahaya dan langkah aman (safety briefing)",
                "Alat pelindung diri sesuai pekerjaan tersedia dan dipakai"));
        m.put("HOT_WORK", List.of(
                "Area kerja bebas bahan mudah terbakar dalam radius 11 meter atau sudah ditutup bahan tahan api",
                "Alat pemadam api ringan (APAR) siap di lokasi",
                "Petugas pengawas api ditunjuk dan berjaga sampai 30 menit setelah pekerjaan selesai",
                "Peralatan las/potong dalam kondisi baik dan terhubung ke arde"));
        m.put("CONFINED_SPACE", List.of(
                "Ruang sudah dikosongkan, dibersihkan, dan saluran masuknya diisolasi (blind/spade)",
                "Ventilasi paksa terpasang dan berjalan",
                "Petugas jaga di luar pintu masuk dengan alat komunikasi",
                "Peralatan penyelamatan darurat siap (tripod, harness, tali)"));
        m.put("ELECTRICAL", List.of(
                "Sumber listrik dimatikan, digembok, dan diberi tag",
                "Tidak ada tegangan terukur di titik kerja (uji sebelum sentuh)",
                "Pembumian sementara terpasang bila diperlukan",
                "Sarung tangan berisolasi dan perlengkapan sesuai kelas tegangan"));
        m.put("HEIGHT", List.of(
                "Perancah atau akses kerja sudah diperiksa dan diberi tanda aman",
                "Full body harness dipakai dan dikaitkan ke titik tambat",
                "Area di bawah dibatasi dan diberi tanda bahaya benda jatuh",
                "Cuaca aman (tidak hujan deras atau angin kencang)"));
        m.put("EXCAVATION", List.of(
                "Utilitas bawah tanah (kabel, pipa) sudah diperiksa dan ditandai",
                "Dinding galian lebih dari 1,2 meter diberi penahan atau kemiringan aman",
                "Pembatas dan tanda di sekeliling galian terpasang",
                "Tangga keluar-masuk galian tersedia"));
        m.put("GENERAL", List.of(
                "Area kerja dibatasi dan diberi tanda",
                "Peralatan kerja diperiksa dan layak pakai"));
        return m;
    }

    /** Validasi & normalisasi daftar jenis pekerjaan (urutan baku, tanpa duplikat). */
    static List<String> workTypes(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            throw ErpException.business("Pilih minimal satu jenis pekerjaan.");
        }
        Set<String> set = new LinkedHashSet<>();
        for (String t : raw) {
            if (!WORK_TYPES.contains(t)) {
                throw ErpException.business("Jenis pekerjaan tidak dikenal: " + t + ".");
            }
            set.add(t);
        }
        List<String> out = new ArrayList<>();
        for (String t : WORK_TYPES) {
            if (set.contains(t)) {
                out.add(t);
            }
        }
        return out;
    }

    static List<String> parseTypes(String csv) {
        List<String> out = new ArrayList<>();
        if (csv != null) {
            for (String s : csv.split(",")) {
                if (!s.isBlank()) {
                    out.add(s.trim());
                }
            }
        }
        return out;
    }

    static boolean gasRequired(List<String> types) {
        return types.stream().anyMatch(GAS_TYPES::contains);
    }

    /** Langkah bawaan untuk jenis pekerjaan terpilih: [workType, label] berurutan (COMMON lebih dulu). */
    static List<String[]> defaultChecks(List<String> types) {
        List<String[]> out = new ArrayList<>();
        for (String label : TEMPLATES.get(COMMON)) {
            out.add(new String[]{COMMON, label});
        }
        for (String t : types) {
            for (String label : TEMPLATES.getOrDefault(t, List.of())) {
                out.add(new String[]{t, label});
            }
        }
        return out;
    }

    /** Alasan uji gas gagal (kosong = lulus). */
    static List<String> gasFailures(BigDecimal o2, BigDecimal lel, BigDecimal h2s, BigDecimal co) {
        List<String> out = new ArrayList<>();
        if (o2.compareTo(O2_MIN) < 0 || o2.compareTo(O2_MAX) > 0) {
            out.add("O2 " + o2.stripTrailingZeros().toPlainString() + "% di luar 19,5–23,5%");
        }
        if (lel.compareTo(LEL_MAX) >= 0) {
            out.add("LEL " + lel.stripTrailingZeros().toPlainString() + "% (harus di bawah 10%)");
        }
        if (h2s.compareTo(H2S_MAX) >= 0) {
            out.add("H2S " + h2s.stripTrailingZeros().toPlainString() + " ppm (harus di bawah 10 ppm)");
        }
        if (co.compareTo(CO_MAX) >= 0) {
            out.add("CO " + co.stripTrailingZeros().toPlainString() + " ppm (harus di bawah 25 ppm)");
        }
        return out;
    }
}
