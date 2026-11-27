package coral.web;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

/** The sign-in page (FR-27). Spring Security handles POST /login and POST /logout. */
@Controller
public class LoginController {

    static final String LAST_USERNAME = "CORAL_LAST_USERNAME";

    @GetMapping("/login")
    String login(HttpServletRequest request, Authentication authentication, HttpSession session, Model model) {
        if (authentication != null && authentication.isAuthenticated() && !(authentication instanceof AnonymousAuthenticationToken)) {
            return "redirect:/";
        }
        // ?error, ?expired and ?logout carry no value, so check that the parameter is present.
        boolean error = request.getParameterMap().containsKey("error");
        String state = error ? "invalid"
                : request.getParameterMap().containsKey("expired") ? "expired"
                : request.getParameterMap().containsKey("logout") ? "signedout" : "default";
        model.addAttribute("state", state);
        Object last = session.getAttribute(LAST_USERNAME);
        session.removeAttribute(LAST_USERNAME);
        model.addAttribute("lastUsername", error && last != null ? last : "");
        return "login";
    }
}
