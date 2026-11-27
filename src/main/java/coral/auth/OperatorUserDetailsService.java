package coral.auth;

import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

/** Loads operators for Spring Security's form login (FR-27). */
@Service
public class OperatorUserDetailsService implements UserDetailsService {

    private final OperatorRepository operators;

    public OperatorUserDetailsService(OperatorRepository operators) {
        this.operators = operators;
    }

    @Override
    public UserDetails loadUserByUsername(String username) {
        Operator operator = operators.findByUsername(username)
                .orElseThrow(() -> new UsernameNotFoundException("No such operator"));
        return User.withUsername(operator.username())
                .password(operator.passwordHash())
                .roles("OPERATOR")
                .build();
    }
}
