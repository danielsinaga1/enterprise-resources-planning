package id.neravoxa.erp.support;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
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
import java.util.List;
import java.util.Map;

/**
 * Server pratinjau lokal modul ERP — <b>hanya untuk pengembangan</b>, tidak ikut dikemas ke aplikasi.
 *
 * <p>Menjalankan konteks uji ({@link ErpTestApplication}: PostgreSQL embedded berisi skema + seed) sebagai
 * server HTTP sungguhan di {@code 127.0.0.1:8091}, sehingga UI bisa dicoba di browser tanpa database,
 * kata sandi, maupun login platform. Setiap permintaan dijalankan sebagai super-admin
 * {@code erp.preview@test.local}. Data hilang saat server dimatikan.
 *
 * <pre>
 *   neravoxa-services&gt; ./gradlew :erp:previewServer
 *   neravoxa-ui&gt;       npm run erp:preview      # http://127.0.0.1:5181/dashboard/erp
 * </pre>
 */
public final class ErpPreviewServer {

    private ErpPreviewServer() {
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
            var auth = new UsernamePasswordAuthenticationToken("erp.preview@test.local", null,
                    List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN")));
            var registration = new FilterRegistrationBean<OncePerRequestFilter>(new OncePerRequestFilter() {
                @Override
                protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                                FilterChain chain) throws ServletException, IOException {
                    SecurityContextHolder.getContext().setAuthentication(auth);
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
