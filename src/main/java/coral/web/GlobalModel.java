package coral.web;

import java.security.Principal;
import java.time.Clock;
import java.time.Duration;

import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.ModelAttribute;

import coral.deployment.DeploymentControl;
import coral.lifecycle.RepairCycleRepository;

/** Values every page needs: theme, signed-in operator, attention count and the deployment pause state. */
@ControllerAdvice
public class GlobalModel {

    static final Duration ATTENTION_WINDOW = Duration.ofHours(24);

    private final RepairCycleRepository cycles;
    private final DeploymentControl deployment;
    private final Clock clock;
    private final coral.config.CoralProperties properties;

    public GlobalModel(RepairCycleRepository cycles, DeploymentControl deployment, Clock clock,
                       coral.config.CoralProperties properties) {
        this.cycles = cycles;
        this.deployment = deployment;
        this.clock = clock;
        this.properties = properties;
    }

    /** System (follow the OS), light or dark; stored in a cookie by coral.js so the first paint is right. */
    @ModelAttribute("theme")
    String theme(@CookieValue(name = "coral-theme", required = false) String cookie) {
        return "light".equals(cookie) || "dark".equals(cookie) ? cookie : "system";
    }

    @ModelAttribute("currentUser")
    String currentUser(Principal principal) {
        return principal == null ? null : principal.getName();
    }

    @ModelAttribute("attentionCount")
    int attentionCount(Principal principal) {
        return principal == null ? 0 : cycles.needsAttention(clock.instant().minus(ATTENTION_WINDOW)).size();
    }

    /** Live parts of every page refresh once per health-check interval (FR-02). */
    @ModelAttribute("liveIntervalSeconds")
    long liveIntervalSeconds() {
        return properties.healthCheckInterval().toSeconds();
    }

    /** The page's own address, so pause and resume return to it: its path and a known list filter only. */
    @ModelAttribute("currentPath")
    String currentPath(jakarta.servlet.http.HttpServletRequest request) {
        String path = request.getRequestURI();
        String filter = request.getParameter("filter");
        String from = request.getParameter("from");
        String query = filter != null && !"all".equals(CycleController.filterName(filter)) ? "?filter=" + CycleController.filterName(filter)
                : from != null && !"all".equals(CycleController.filterName(from)) ? "?from=" + CycleController.filterName(from) : "";
        return DashboardController.safeReturn(path + query);
    }

    @ModelAttribute("deploymentState")
    DeploymentControl.State deploymentState(Principal principal) {
        return principal == null ? null : deployment.state();
    }
}
