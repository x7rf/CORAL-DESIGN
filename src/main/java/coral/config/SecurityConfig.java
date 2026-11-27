package coral.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;

/**
 * Session-based form login with CSRF protection (framework defaults).
 * Everything except the sign-in page and static assets requires a signed-in operator (NFR-03).
 */
@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/login", "/css/**", "/js/**", "/icons/**", "/favicon.svg", "/error").permitAll()
                .anyRequest().authenticated())
            .formLogin(form -> form
                .loginPage("/login")
                .defaultSuccessUrl("/", true)
                .failureHandler(rememberUsernameOnFailure())
                .permitAll())
            .logout(logout -> logout
                .logoutUrl("/logout")
                .logoutSuccessUrl("/login?logout")
                .deleteCookies("JSESSIONID")
                .permitAll())
            .sessionManagement(session -> session
                .invalidSessionUrl("/login?expired"));
        return http.build();
    }

    /** Keeps the typed username (never the password) for the next sign-in attempt, without putting it in the URL. */
    private static AuthenticationFailureHandler rememberUsernameOnFailure() {
        SimpleUrlAuthenticationFailureHandler toLogin = new SimpleUrlAuthenticationFailureHandler("/login?error");
        return (request, response, exception) -> {
            request.getSession().setAttribute("CORAL_LAST_USERNAME", request.getParameter("username"));
            toLogin.onAuthenticationFailure(request, response, exception);
        };
    }

    /** BCrypt stores a random salt inside every hash (NFR-04). */
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
