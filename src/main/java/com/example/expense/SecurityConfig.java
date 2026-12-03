package com.example.expense;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.jdbc.JdbcDaoImpl;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.sql.DataSource;
import java.io.IOException;

/**
 * Spring Security backed by the app_user / app_role / app_user_role tables (db/migration).
 *
 * Roles:
 *   EMPLOYEE -> submit expenses, see own expenses
 *   MANAGER  -> also see all expenses and approve/reject (the "managers" candidate group in the BPMN)
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    /** Loads users and their roles from the database on every login. */
    @Bean
    UserDetailsService userDetailsService(DataSource dataSource) {
        JdbcDaoImpl users = new JdbcDaoImpl();
        users.setDataSource(dataSource);
        users.setUsersByUsernameQuery(
                "select username, password, enabled from app_user where username = ?");
        // Role names are stored without a prefix; Spring Security's hasRole("X") checks for ROLE_X
        users.setAuthoritiesByUsernameQuery("""
                select u.username, 'ROLE_' || r.name
                from app_user u
                join app_user_role ur on ur.user_id = u.id
                join app_role r on r.id = ur.role_id
                where u.username = ?""");
        return users;
    }

    /** Reads the {bcrypt} prefix stored with each password, so the algorithm can change later. */
    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/tasks/**").hasRole("MANAGER")
                .requestMatchers(HttpMethod.POST, "/expenses").hasRole("EMPLOYEE")
                // Form.io designs: anyone logged in can read them (to render), only managers can change them
                .requestMatchers(HttpMethod.PUT, "/forms/**").hasRole("MANAGER")
                // Process modeller (bpmn-js): managers only, reading included (models show the whole process)
                .requestMatchers("/models", "/models/**").hasRole("MANAGER")
                // The React app's manager pages (UiController), when opened by their address
                .requestMatchers(UiController.MANAGER_PAGES).hasRole("MANAGER")
                .anyRequest().authenticated())
            // Browser: Spring's login page at /login, then a session cookie
            .formLogin(form -> form.defaultSuccessUrl("/", true))
            // Scripts (PowerShell, curl): send the username and password with every request
            .httpBasic(Customizer.withDefaults())
            .logout(Customizer.withDefaults())
            // CSRF protection for the browser session: the token is in the XSRF-TOKEN cookie
            // and the React page sends it back in the X-XSRF-TOKEN header.
            // Requests that carry their own credentials (HTTP Basic) are not cookie-based, so they skip it.
            .csrf(csrf -> csrf
                .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                .ignoringRequestMatchers(request -> request.getHeader("Authorization") != null))
            .addFilterAfter(new CsrfCookieFilter(), BasicAuthenticationFilter.class);
        return http.build();
    }

    /** Spring Security 6 creates the CSRF token lazily; touch it so the cookie is always sent to the page. */
    private static final class CsrfCookieFilter extends OncePerRequestFilter {
        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            CsrfToken token = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
            if (token != null) {
                token.getToken();
            }
            chain.doFilter(request, response);
        }
    }
}
