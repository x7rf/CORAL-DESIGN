package bank.admin;

import java.util.Arrays;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.WebAuthenticationDetails;

@Configuration
@ConditionalOnWebApplication
class Security {
    @Bean
    AuthenticationProvider staffAuthentication(Administrators admins) {
        return new AuthenticationProvider() {
            @Override public Authentication authenticate(Authentication request) {
                var details = (WebAuthenticationDetails) request.getDetails();
                char[] password = request.getCredentials().toString().toCharArray();
                try {
                    var attempt = admins.authenticate(request.getName(), password, details.getRemoteAddress());
                    if (attempt.throttled()) throw new LockedException("Login temporarily limited.");
                    if (attempt.staff() == null) throw new BadCredentialsException("Invalid credentials.");
                    return UsernamePasswordAuthenticationToken.authenticated(
                            attempt.staff(), null, AuthorityUtils.createAuthorityList("ROLE_ADMIN"));
                } finally {
                    Arrays.fill(password, '\0');
                }
            }

            @Override public boolean supports(Class<?> type) {
                return type == UsernamePasswordAuthenticationToken.class;
            }
        };
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, Administrators admins) throws Exception {
        return http
                .authorizeHttpRequests(routes -> routes
                        .requestMatchers("/login/", "/static/**", "/error", "/health", "/version").permitAll()
                        .anyRequest().access((authentication, context) -> new AuthorizationDecision(
                                authentication.get().getPrincipal() instanceof Administrators.Staff staff
                                        && admins.active(staff))))
                .formLogin(form -> form.loginPage("/login/").loginProcessingUrl("/login/")
                        .usernameParameter("email").defaultSuccessUrl("/", true)
                        .failureHandler((request, response, exception) ->
                                response.sendRedirect(request.getContextPath() + "/login/"
                                        + (exception instanceof LockedException ? "?limited" : "?error"))))
                .logout(logout -> logout.logoutUrl("/logout/").logoutSuccessUrl("/login/")
                        .invalidateHttpSession(true).deleteCookies("JSESSIONID"))
                .build();
    }
}
