package com.vidya.web.layout;

import com.vidya.master.school.service.SchoolService;
import com.vidya.security.dto.PlatformUserResponse;
import com.vidya.security.service.AuthService;
import com.vidya.security.user.PlatformUserDetails;
import com.vidya.web.app.AppHomeController;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/**
 * Adds the shared-layout data to every signed-in page under {@code com.vidya.web.app}:
 * <ul>
 *   <li>{@code currentUser}: the same data as {@code GET /api/v1/auth/me}, read once per request;</li>
 *   <li>{@code shell}: an {@link AppShell} with the names, role, workspace and the
 *       permission-filtered menu.</li>
 * </ul>
 * Pages read {@code currentUser} with {@code @ModelAttribute("currentUser")} instead of loading it again.
 */
@Slf4j
@ControllerAdvice(basePackageClasses = AppHomeController.class)
public class AppShellAdvice {

    private final AuthService authService;
    private final WebNavigation navigation;
    private final ObjectProvider<SchoolService> schoolService;

    public AppShellAdvice(AuthService authService, WebNavigation navigation, ObjectProvider<SchoolService> schoolService) {
        this.authService = authService;
        this.navigation = navigation;
        this.schoolService = schoolService;
    }

    @ModelAttribute
    public void addShell(Model model) {
        PlatformUserDetails principal = currentPrincipal();
        if (principal == null) {
            return; // never happens on /app (the web chain requires sign-in); keep pages from failing oddly
        }
        PlatformUserResponse user = authService.getCurrentUser();
        model.addAttribute("currentUser", user);

        String workspaceType = AppShell.workspaceType(user.getAccountScope());
        model.addAttribute("shell", new AppShell(
                user.getFullName() != null && !user.getFullName().isBlank() ? user.getFullName() : user.getEmail(),
                AppShell.initials(user.getFullName(), user.getEmail()),
                user.getEmail(),
                AppShell.roleLabel(user.getPlatformRole()),
                workspaceName(user, workspaceType),
                workspaceType,
                navigation.visibleFor(principal)));
    }

    /** The school's name for school accounts; otherwise the workspace type. Never fails the page. */
    private String workspaceName(PlatformUserResponse user, String fallback) {
        if (user.getSchoolId() == null) {
            return fallback;
        }
        SchoolService schools = schoolService.getIfAvailable();
        if (schools != null) {
            try {
                String name = schools.getSchoolById(user.getSchoolId()).schoolName();
                if (name != null && !name.isBlank()) {
                    return name;
                }
            } catch (RuntimeException ex) {
                log.debug("Web layout: school name unavailable for school [{}] ({})",
                        user.getSchoolId(), ex.getClass().getSimpleName());
            }
        }
        return user.getTenantCode() != null ? user.getTenantCode() : fallback;
    }

    private static PlatformUserDetails currentPrincipal() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getPrincipal() instanceof PlatformUserDetails user
                ? user : null;
    }
}
