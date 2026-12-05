package com.vidya.web.app;

import com.vidya.master.analytics.dto.PlatformDashboard;
import com.vidya.master.analytics.service.PlatformDashboardService;
import com.vidya.security.dto.PlatformUserResponse;
import com.vidya.security.user.PlatformUserDetails;
import com.vidya.web.layout.AppShell;
import com.vidya.web.layout.WebNavigation;
import com.vidya.web.layout.WebPage;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;

import java.util.List;

/**
 * Landing page after sign-in ({@code /app}), inside the shared layout.
 *
 * <ul>
 *   <li>Platform accounts with the dashboard permission get the Platform dashboard
 *       ({@link PlatformDashboardService}, which enforces that rule again on its own).</li>
 *   <li>Everyone else gets the account overview. Their role dashboards come in later steps.</li>
 * </ul>
 * The user and layout data come from {@link com.vidya.web.layout.AppShellAdvice}.
 */
@Controller
@RequiredArgsConstructor
public class AppHomeController {

    private final PlatformDashboardService platformDashboardService;

    @GetMapping("/app")
    public String home(@ModelAttribute("currentUser") PlatformUserResponse user,
                       @ModelAttribute("shell") AppShell shell,
                       @AuthenticationPrincipal PlatformUserDetails viewer,
                       Model model) {
        String firstName = user.getFirstName() != null && !user.getFirstName().isBlank()
                ? user.getFirstName() : shell.displayName();

        if (PlatformDashboardService.canView(viewer)) {
            PlatformDashboard dashboard = platformDashboardService.build(viewer);
            model.addAttribute("dashboard", dashboard);
            model.addAttribute("page", new WebPage(
                    shell.workspaceType(),
                    "Welcome back, " + firstName,
                    dashboard.todayLabel(),
                    WebNavigation.HOME,
                    List.of(new WebPage.Crumb("Dashboard", null))));
            return "app/platform-dashboard";
        }

        model.addAttribute("page", new WebPage(
                shell.workspaceType(),
                "Welcome, " + firstName,
                "Your account and workspace at a glance.",
                WebNavigation.HOME,
                List.of(new WebPage.Crumb("Home", null))));
        model.addAttribute("permissionCount", user.getPermissions() == null ? 0 : user.getPermissions().size());
        return "app/home";
    }
}
