package com.vidya.web.app.users;

import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.DuplicateResourceException;
import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.common.exception.ResourceNotFoundException;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.UserStatus;
import com.vidya.security.user.PlatformUserDetails;
import com.vidya.security.usermanagement.AccountAction;
import com.vidya.security.usermanagement.PlatformUserManagementService;
import com.vidya.security.usermanagement.UserManagementViews;
import com.vidya.web.app.school.SchoolViewHelper;
import com.vidya.web.error.WebPageNotFoundException;
import com.vidya.web.layout.WebPage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.util.UriComponentsBuilder;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Platform User Management pages: the directory ({@code /app/users}), account creation, the profile page
 * ({@code /app/users/{userCode}}), profile editing and every account, role and session action.
 *
 * <p>Every handler is authorized ({@link UserWebAccess}: platform account + database permission) and the
 * service authorizes again and decides which accounts the caller may change. Accounts are addressed by their
 * user code and loaded from the database; the actor is always the authenticated principal. Ids that only
 * exist as form targets (role assignment, session) are checked by the service to belong to that account.
 * No account type, role, permission, status or actor is ever trusted from the browser. Every form posts with
 * CSRF protection and redirects back (POST/redirect/GET); creation shows the temporary password exactly once.
 */
@Slf4j
@Controller
@RequestMapping(UserListQuery.PATH)
@RequiredArgsConstructor
public class UserWebController {

    public static final String NAV_KEY = "users";
    public static final List<String> TABS = List.of("overview", "access", "sessions", "activity");

    /** Shown once on the profile page right after creation. */
    public record NewCredentials(String email, String temporaryPassword) {
    }

    record Tab(String key, String label, String href) {
    }

    private static final Pattern CODE = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{0,49}$");

    private final PlatformUserManagementService userService;
    private final SchoolViewHelper viewHelper;
    private final UserViewHelper userViewHelper;

    @ModelAttribute("vh")
    public SchoolViewHelper viewHelper() {
        return viewHelper;
    }

    @ModelAttribute("uv")
    public UserViewHelper userViewHelper() {
        return userViewHelper;
    }

    // ============================== directory ==============================

    @GetMapping
    @PreAuthorize(UserWebAccess.READ)
    public String list(@RequestParam(required = false) String q,
                       @RequestParam(required = false) String type,
                       @RequestParam(required = false) String status,
                       @RequestParam(required = false) String role,
                       @RequestParam(required = false) String lock,
                       @RequestParam(required = false) String sort,
                       @RequestParam(required = false) String dir,
                       @RequestParam(required = false) Integer page,
                       @RequestParam(required = false) Integer size,
                       @AuthenticationPrincipal PlatformUserDetails viewer,
                       Model model) {
        UserListQuery query = UserListQuery.parse(q, type, status, role, lock, sort, dir, page, size);
        UserManagementViews.Overview overview = null;
        Page<UserManagementViews.UserRow> rows = null;
        List<UserManagementViews.RoleOption> roles = List.of();
        try {
            overview = userService.overview();
            roles = userService.filterRoles();
        } catch (DataAccessException ex) {
            log.error("User overview could not be loaded", ex);
        }
        try {
            rows = userService.search(query.criteria(), query.pageable());
        } catch (DataAccessException ex) {
            log.error("User directory could not be loaded", ex);
        }
        model.addAttribute("query", query);
        model.addAttribute("overview", overview);
        model.addAttribute("rows", rows);
        model.addAttribute("roles", roles);
        model.addAttribute("types", UserManagementViews.MANAGED_TYPES.stream().sorted().toList());
        model.addAttribute("statuses", UserStatus.values());
        model.addAttribute("locks", UserManagementViews.LockFilter.values());
        model.addAttribute("pageSizes", List.of(10, 20, 50));
        model.addAttribute("canCreate", viewer.hasPermission("USER_CREATE"));
        model.addAttribute("page", new WebPage("Platform", "Platform users",
                "Platform and community accounts: access, status and sessions.", NAV_KEY,
                List.of(new WebPage.Crumb("Platform users", null))));
        return "app/users/list";
    }

    // ============================== create ==============================

    @GetMapping("/new")
    @PreAuthorize(UserWebAccess.CREATE)
    public String createForm(Model model) {
        return createView(model, new CreateForm(null, null, null, null, null), null);
    }

    @PostMapping
    @PreAuthorize(UserWebAccess.CREATE)
    public String create(@RequestParam(required = false) String firstName,
                         @RequestParam(required = false) String lastName,
                         @RequestParam(required = false) String email,
                         @RequestParam(required = false) String phone,
                         @RequestParam(required = false) String accountType,
                         Model model, RedirectAttributes redirect) {
        CreateForm form = new CreateForm(firstName, lastName, email, phone, accountType);
        PlatformRole type = parseEnum(PlatformRole.class, accountType);
        if (type == null || !userService.creatableTypes().contains(type)) {
            return createView(model, form, "Choose an account type you are allowed to create.");
        }
        try {
            UserManagementViews.Created created = userService.create(new UserManagementViews.CreateCommand(
                    firstName, lastName, email, phone, type));
            redirect.addFlashAttribute("newCredentials", new NewCredentials(created.email(), created.temporaryPassword()));
            redirect.addFlashAttribute("flashSuccess", "Account created. Share the temporary password securely; it is shown only once.");
            return "redirect:" + profilePath(created.userCode(), null);
        } catch (DuplicateResourceException ex) {
            return createView(model, form, "An account with this e-mail address already exists.");
        } catch (BusinessException ex) {
            return createView(model, form, safeMessage(ex.getMessage()));
        } catch (AccessDeniedException ex) {
            if (ex instanceof AuthorizationDeniedException) {
                throw ex;
            }
            return createView(model, form, "You cannot create an account with more authority than you hold.");
        } catch (DataIntegrityViolationException ex) {
            log.info("Account creation refused by the database: {}", ex.getMostSpecificCause().getMessage());
            return createView(model, form, "The account could not be saved. The e-mail address may already be in use.");
        }
    }

    /** Values echoed back into the creation form after a validation error (never a password). */
    public record CreateForm(String firstName, String lastName, String email, String phone, String accountType) {
    }

    private String createView(Model model, CreateForm form, String error) {
        model.addAttribute("form", form);
        model.addAttribute("formError", error);
        model.addAttribute("types", userService.creatableTypes());
        model.addAttribute("page", new WebPage("Platform users", "New platform account",
                "Creates a platform account with a one-time temporary password.", NAV_KEY,
                List.of(new WebPage.Crumb("Platform users", UserListQuery.PATH), new WebPage.Crumb("New account", null))));
        return "app/users/create";
    }

    // ============================== profile ==============================

    @GetMapping("/{code}")
    @PreAuthorize(UserWebAccess.READ)
    public String detail(@PathVariable String code, @RequestParam(required = false) String tab,
                         @AuthenticationPrincipal PlatformUserDetails viewer, Model model) {
        UserManagementViews.Detail d = load(code);
        List<Tab> tabs = new ArrayList<>();
        for (String key : TABS) {
            boolean visible = switch (key) {
                // The service leaves a section empty without its permission; checked again here.
                case "access" -> d.access() != null && viewer.hasPermission("ACCESS_CONTROL_READ");
                case "sessions" -> d.sessions() != null && viewer.hasPermission("SESSION_READ");
                case "activity" -> d.audit() != null && viewer.hasPermission("AUDIT_READ");
                default -> true;
            };
            if (visible) {
                tabs.add(new Tab(key, tabLabel(key), profilePath(d.profile().userCode(), key)));
            }
        }
        String current = tabs.stream().map(Tab::key).filter(k -> k.equals(tab)).findFirst().orElse("overview");

        boolean canUpdate = d.manageable() && viewer.hasPermission("USER_UPDATE");
        boolean canManageRoles = d.manageable() && d.access() != null && viewer.hasPermission("ACCESS_CONTROL_MANAGE");
        boolean canManageSessions = d.manageable() && viewer.hasPermission("SESSION_MANAGE");
        model.addAttribute("d", d);
        model.addAttribute("p", d.profile());
        model.addAttribute("tab", current);
        model.addAttribute("tabs", tabs);
        model.addAttribute("canUpdate", canUpdate);
        model.addAttribute("actions", canUpdate ? d.actions() : List.of());
        model.addAttribute("actionKeys", canUpdate ? d.actions().stream().map(Enum::name).toList() : List.of());
        model.addAttribute("canManageRoles", canManageRoles);
        model.addAttribute("assignable", canManageRoles && "access".equals(current) ? userService.assignableRoles(d.id()) : List.of());
        model.addAttribute("canManageSessions", canManageSessions);
        model.addAttribute("page", new WebPage("Platform users", d.profile().fullName(), d.profile().userCode(), NAV_KEY,
                List.of(new WebPage.Crumb("Platform users", UserListQuery.PATH), new WebPage.Crumb(d.profile().fullName(), null))));
        return "app/users/detail";
    }

    // ============================== edit profile ==============================

    @GetMapping("/{code}/edit")
    @PreAuthorize(UserWebAccess.UPDATE)
    public String editForm(@PathVariable String code, Model model, RedirectAttributes redirect) {
        UserManagementViews.Detail d = load(code);
        if (!d.manageable()) {
            redirect.addFlashAttribute("flashError", d.restriction());
            return "redirect:" + profilePath(d.profile().userCode(), null);
        }
        UserManagementViews.Profile p = d.profile();
        return editView(model, d, new EditForm(p.firstName(), p.lastName(), p.email(), p.phone(), p.version()), null);
    }

    @PostMapping("/{code}/edit")
    @PreAuthorize(UserWebAccess.UPDATE)
    public String edit(@PathVariable String code,
                       @RequestParam(required = false) String firstName,
                       @RequestParam(required = false) String lastName,
                       @RequestParam(required = false) String email,
                       @RequestParam(required = false) String phone,
                       @RequestParam(required = false) Long version,
                       Model model, RedirectAttributes redirect) {
        UserManagementViews.Detail d = load(code);
        EditForm form = new EditForm(firstName, lastName, email, phone, version == null ? -1 : version);
        if (!d.manageable()) {
            redirect.addFlashAttribute("flashError", d.restriction());
            return "redirect:" + profilePath(d.profile().userCode(), null);
        }
        try {
            userService.updateProfile(d.id(), new UserManagementViews.ProfileCommand(firstName, lastName, email, phone,
                    version == null ? -1 : version));
            redirect.addFlashAttribute("flashSuccess", "Profile saved.");
            return "redirect:" + profilePath(d.profile().userCode(), null);
        } catch (DuplicateResourceException ex) {
            return editView(model, d, form, "An account with this e-mail address already exists.");
        } catch (BusinessException ex) {
            return editView(model, d, form, safeMessage(ex.getMessage()));
        } catch (ConcurrencyFailureException ex) {
            redirect.addFlashAttribute("flashError",
                    "Someone else changed this account after you opened the form, so nothing was saved. Review the current values and try again.");
            return "redirect:" + profilePath(d.profile().userCode(), null);
        } catch (DataIntegrityViolationException ex) {
            return editView(model, d, form, "The profile could not be saved. The e-mail address may already be in use.");
        } catch (AccessDeniedException ex) {
            if (ex instanceof AuthorizationDeniedException) {
                throw ex;
            }
            redirect.addFlashAttribute("flashError", safeMessage(ex.getMessage()));
            return "redirect:" + profilePath(d.profile().userCode(), null);
        }
    }

    /** Editable profile fields; {@code version} detects concurrent changes. */
    public record EditForm(String firstName, String lastName, String email, String phone, long version) {
    }

    private String editView(Model model, UserManagementViews.Detail d, EditForm form, String error) {
        model.addAttribute("d", d);
        model.addAttribute("p", d.profile());
        model.addAttribute("form", form);
        model.addAttribute("formError", error);
        model.addAttribute("page", new WebPage("Platform users", "Edit profile", d.profile().userCode(), NAV_KEY,
                List.of(new WebPage.Crumb("Platform users", UserListQuery.PATH),
                        new WebPage.Crumb(d.profile().fullName(), profilePath(d.profile().userCode(), null)),
                        new WebPage.Crumb("Edit profile", null))));
        return "app/users/edit";
    }

    // ============================== account status and lock ==============================

    @PostMapping("/{code}/account")
    @PreAuthorize(UserWebAccess.UPDATE)
    public String account(@PathVariable String code,
                          @RequestParam(required = false) String action,
                          @RequestParam(required = false) String reason,
                          @RequestParam(required = false) String lockFor,
                          RedirectAttributes redirect) {
        UserManagementViews.Detail d = load(code);
        AccountAction a = parseEnum(AccountAction.class, action);
        if (a == null || !d.manageable() || !a.appliesTo(d.facts())) {
            redirect.addFlashAttribute("flashError", d.manageable()
                    ? "That action does not apply to the account's current status. The page shows the latest state."
                    : d.restriction());
            return redirectTo(d, null);
        }
        Duration duration = lockFor == null ? null : UserViewHelper.LOCK_DURATIONS.get(lockFor.strip());
        if (a == AccountAction.LOCK && duration == null) {
            redirect.addFlashAttribute("flashError", "Choose how long the account stays locked.");
            return redirectTo(d, null);
        }
        if (a.removesAccess() && (reason == null || reason.isBlank())) {
            redirect.addFlashAttribute("flashError", "Give a reason.");
            return redirectTo(d, null);
        }
        return run(d, null, redirect, () -> {
            int ended = userService.changeAccount(d.id(), a, reason, duration);
            String done = switch (a) {
                case ACTIVATE -> "Account activated.";
                case DEACTIVATE -> "Account deactivated.";
                case SUSPEND -> "Account suspended.";
                case LOCK -> "Account locked.";
                case UNLOCK -> "Account unlocked.";
            };
            return a.removesAccess() ? done + " " + ended + " active session(s) ended." : done;
        });
    }

    // ============================== roles ==============================

    @PostMapping("/{code}/roles")
    @PreAuthorize(UserWebAccess.ROLES_MANAGE)
    public String assignRole(@PathVariable String code, @RequestParam(required = false) String roleId,
                             @RequestParam(required = false) String notes, RedirectAttributes redirect) {
        UserManagementViews.Detail d = load(code);
        UUID id = parseUuid(roleId);
        if (id == null) {
            redirect.addFlashAttribute("flashError", "Choose a role.");
            return redirectTo(d, "access");
        }
        return run(d, "access", redirect, () -> "Role " + userService.assignRole(d.id(), id, notes) + " assigned.");
    }

    @PostMapping("/{code}/roles/{assignmentId}/revoke")
    @PreAuthorize(UserWebAccess.ROLES_MANAGE)
    public String revokeRole(@PathVariable String code, @PathVariable String assignmentId, RedirectAttributes redirect) {
        UserManagementViews.Detail d = load(code);
        UUID id = parseUuid(assignmentId);
        if (id == null) {
            redirect.addFlashAttribute("flashError", "That role assignment was not found for this account.");
            return redirectTo(d, "access");
        }
        return run(d, "access", redirect, () -> "Role " + userService.revokeRole(d.id(), id) + " revoked.");
    }

    // ============================== sessions ==============================

    @PostMapping("/{code}/sessions/{sessionId}/revoke")
    @PreAuthorize(UserWebAccess.SESSIONS_MANAGE)
    public String revokeSession(@PathVariable String code, @PathVariable String sessionId, RedirectAttributes redirect) {
        UserManagementViews.Detail d = load(code);
        UUID id = parseUuid(sessionId);
        if (id == null) {
            redirect.addFlashAttribute("flashError", "That session was not found for this account.");
            return redirectTo(d, "sessions");
        }
        return run(d, "sessions", redirect, () -> {
            userService.revokeSession(d.id(), id);
            return "Session revoked. It can no longer be used.";
        });
    }

    @PostMapping("/{code}/sessions/revoke-all")
    @PreAuthorize(UserWebAccess.SESSIONS_MANAGE)
    public String revokeAllSessions(@PathVariable String code, RedirectAttributes redirect) {
        UserManagementViews.Detail d = load(code);
        return run(d, "sessions", redirect, () -> userService.revokeAllSessions(d.id()) + " session(s) revoked.");
    }

    // ============================== helpers ==============================

    private UserManagementViews.Detail load(String code) {
        if (code == null || !CODE.matcher(code).matches()) {
            throw new WebPageNotFoundException();
        }
        return userService.findByCode(code).orElseThrow(WebPageNotFoundException::new);
    }

    /** Runs an action and turns refusals into a message; programming errors still reach the error page. */
    private String run(UserManagementViews.Detail d, String tab, RedirectAttributes redirect, Supplier<String> action) {
        try {
            redirect.addFlashAttribute("flashSuccess", action.get());
        } catch (AuthorizationDeniedException ex) {
            throw ex; // a permission the handler did not cover: the 403 page
        } catch (AccessDeniedException ex) {
            redirect.addFlashAttribute("flashError", safeMessage(ex.getMessage()));
        } catch (InvalidStateTransitionException ex) {
            redirect.addFlashAttribute("flashError",
                    "That action does not apply to the account's current status. It may already have been done; the page shows the latest state.");
        } catch (ResourceNotFoundException ex) {
            redirect.addFlashAttribute("flashError", "That record was not found for this account.");
        } catch (BusinessException | DuplicateResourceException ex) {
            redirect.addFlashAttribute("flashError", safeMessage(ex.getMessage()));
        } catch (ConcurrencyFailureException ex) {
            log.info("Concurrent change on account {}: {}", d.profile().userCode(), ex.getMessage());
            redirect.addFlashAttribute("flashError",
                    "Someone else changed this account at the same time, so nothing was saved. Check the current state and try again.");
        } catch (DataIntegrityViolationException ex) {
            log.warn("Account {} change refused by the database: {}", d.profile().userCode(), ex.getMostSpecificCause().getMessage());
            redirect.addFlashAttribute("flashError", "The change could not be saved. Reload the page and try again.");
        }
        return redirectTo(d, tab);
    }

    private static String safeMessage(String message) {
        return message == null || message.isBlank() || message.length() > 300 ? "The action could not be completed." : message;
    }

    static String profilePath(String userCode, String tab) {
        UriComponentsBuilder b = UriComponentsBuilder.fromPath(UserListQuery.PATH).pathSegment(userCode);
        if (tab != null && !"overview".equals(tab)) {
            b.queryParam("tab", tab);
        }
        return b.encode().build().toUriString();
    }

    private static String redirectTo(UserManagementViews.Detail d, String tab) {
        return "redirect:" + profilePath(d.profile().userCode(), tab);
    }

    private static String tabLabel(String key) {
        return Map.of("overview", "Overview", "access", "Roles & permissions", "sessions", "Sessions & sign-ins",
                "activity", "Audit history").getOrDefault(key, key);
    }

    private static UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value.strip());
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }
}
