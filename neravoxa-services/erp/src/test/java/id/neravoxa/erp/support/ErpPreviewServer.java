package id.neravoxa.erp.support;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Server pratinjau lokal modul ERP — <b>hanya untuk pengembangan</b>, tidak ikut dikemas ke aplikasi.
 *
 * <p>Menjalankan konteks uji ({@link ErpTestApplication}: PostgreSQL embedded berisi skema + seed) sebagai
 * server HTTP sungguhan di {@code 127.0.0.1:8091}, sehingga UI bisa dicoba di browser tanpa database,
 * kata sandi, maupun login platform. Setiap permintaan dijalankan sebagai super-admin
 * {@code erp.preview@test.local}, kecuali browser mengirim cookie {@value #AS_COOKIE} berisi
 * {@code email|ROLE,ROLE} (di-URL-encode) — dipakai pemilih pengguna di UI pratinjau untuk mencoba alur
 * multi-pengguna (persetujuan berjenjang) dan tampilan per-role. Data hilang saat server dimatikan.
 *
 * <pre>
 *   neravoxa-services&gt; ./gradlew :erp:previewServer
 *   neravoxa-ui&gt;       npm run erp:preview      # http://127.0.0.1:5181/dashboard/erp
 * </pre>
 */
public final class ErpPreviewServer {

    /** Cookie penyamaran pengguna pratinjau: {@code email|ROLE,ROLE}. */
    static final String AS_COOKIE = "erp_preview_as";
    private static final Pattern AS_VALUE = Pattern.compile("([A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+)\\|([A-Z_]+(?:,[A-Z_]+)*)");

    private ErpPreviewServer() {
    }

    /** Autentikasi untuk permintaan ini: dari cookie pratinjau bila sah, selain itu super-admin bawaan. */
    static UsernamePasswordAuthenticationToken authenticationFor(HttpServletRequest request) {
        String email = "erp.preview@test.local";
        List<String> roles = List.of("SUPER_ADMIN");
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (!AS_COOKIE.equals(cookie.getName())) {
                    continue;
                }
                try {
                    Matcher m = AS_VALUE.matcher(URLDecoder.decode(cookie.getValue(), StandardCharsets.UTF_8));
                    if (m.matches()) {
                        email = m.group(1);
                        roles = Arrays.asList(m.group(2).split(","));
                    }
                } catch (IllegalArgumentException ignored) {
                    // Nilai cookie rusak: tetap sebagai super-admin bawaan.
                }
            }
        }
        return new UsernamePasswordAuthenticationToken(email, null,
                roles.stream().map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList());
    }

    public static void main(String[] args) {
        SpringApplication app = new SpringApplication(ErpTestApplication.class);
        app.setAdditionalProfiles("preview");
        // Hanya loopback: server ini tanpa autentikasi, jadi tidak boleh terjangkau dari jaringan.
        app.setDefaultProperties(Map.of("server.port", "8091", "server.address", "127.0.0.1"));
        app.run(args);
    }

    /** Aktif hanya pada profil {@code preview}; tes integrasi (tanpa profil itu) tidak terpengaruh. */
    @Configuration
    @Profile("preview")
    static class PreviewSecurity {

        @Bean
        FilterRegistrationBean<OncePerRequestFilter> erpPreviewAdminFilter() {
            var registration = new FilterRegistrationBean<OncePerRequestFilter>(new OncePerRequestFilter() {
                @Override
                protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                                FilterChain chain) throws ServletException, IOException {
                    SecurityContextHolder.getContext().setAuthentication(authenticationFor(request));
                    try {
                        chain.doFilter(request, response);
                    } finally {
                        SecurityContextHolder.clearContext();
                    }
                }
            });
            registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
            return registration;
        }
    }
}
