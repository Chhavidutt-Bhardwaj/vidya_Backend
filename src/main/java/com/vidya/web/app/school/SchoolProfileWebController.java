package com.vidya.web.app.school;

import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.DuplicateResourceException;
import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.common.exception.ResourceNotFoundException;
import com.vidya.master.school.dto.SchoolAddressResponse;
import com.vidya.master.school.dto.SchoolBoardAffiliationResponse;
import com.vidya.master.school.dto.SchoolBranchResponse;
import com.vidya.master.school.dto.SchoolContactResponse;
import com.vidya.master.school.dto.SchoolResponse;
import com.vidya.master.school.entity.BoardAffiliationLevel;
import com.vidya.master.school.entity.BoardAffiliationStatus;
import com.vidya.master.school.entity.BoardAffiliationType;
import com.vidya.master.school.entity.BranchStatus;
import com.vidya.master.school.entity.SchoolAddressType;
import com.vidya.master.school.entity.SchoolBoard;
import com.vidya.master.school.entity.SchoolContactType;
import com.vidya.master.school.entity.SchoolType;
import com.vidya.master.school.service.SchoolDetailService;
import com.vidya.master.school.service.SchoolService;
import com.vidya.web.app.school.form.AddressForm;
import com.vidya.web.app.school.form.BoardForm;
import com.vidya.web.app.school.form.BranchForm;
import com.vidya.web.app.school.form.ContactForm;
import com.vidya.web.app.school.form.SchoolDetailsForm;
import com.vidya.web.error.WebPageNotFoundException;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Editing a school's profile: core details, branches, contacts, addresses and board affiliations.
 *
 * <ul>
 *   <li>All handlers need {@link SchoolWebAccess#UPDATE} (platform account + SCHOOL_UPDATE).</li>
 *   <li>Forms bind to dedicated form classes with only the editable fields (no mass assignment: ids,
 *       school, status, audit fields can never be posted).</li>
 *   <li>Child records are addressed through the school's URL; the services refuse a child id that
 *       belongs to another school, so changing an id in the URL cannot reach another school.</li>
 *   <li>Branches are chosen by branch code and resolved with one database query scoped to this
 *       school ({@code SchoolService.findBranchByCode}); a branch of another school is never found.</li>
 * </ul>
 */
@Slf4j
@Controller
@RequestMapping(SchoolPages.LIST_PATH + "/{code}")
@RequiredArgsConstructor
public class SchoolProfileWebController {

    private static final String FORM_VIEW = "app/schools/form";

    private final SchoolService schoolService;
    private final SchoolDetailService detailService;
    private final SchoolPages pages;
    private final SchoolViewHelper viewHelper;

    @ModelAttribute("vh")
    public SchoolViewHelper viewHelper() {
        return viewHelper;
    }

    /** Empty text fields become null (so optional fields are not stored as ""). */
    @InitBinder
    void trimStrings(WebDataBinder binder) {
        binder.registerCustomEditor(String.class, new org.springframework.beans.propertyeditors.StringTrimmerEditor(true));
    }

    // ============================== Core details ==============================

    @GetMapping("/edit")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String editSchool(@PathVariable String code, Model model) {
        SchoolResponse school = pages.load(code);
        return schoolForm(school, SchoolDetailsForm.from(school), model);
    }

    @PostMapping("/edit")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String saveSchool(@PathVariable String code,
                             @Valid @ModelAttribute("form") SchoolDetailsForm form, BindingResult errors,
                             Model model, RedirectAttributes redirect) {
        SchoolResponse school = pages.load(code);
        if (errors.hasErrors()) {
            return schoolForm(school, form, model);
        }
        try {
            schoolService.updateSchool(school.id(), form.toRequest());
        } catch (BusinessException | DuplicateResourceException ex) {
            model.addAttribute("formError", SchoolPages.messageFor(ex));
            return schoolForm(school, form, model);
        }
        redirect.addFlashAttribute("flashSuccess", "School details saved.");
        return SchoolPages.redirectTo(school, null);
    }

    private String schoolForm(SchoolResponse school, SchoolDetailsForm form, Model model) {
        model.addAttribute("form", form);
        model.addAttribute("boards", SchoolBoard.values());
        model.addAttribute("schoolTypes", SchoolType.values());
        return formView(model, school, "school", "Edit school details", null, "/edit", null);
    }

    // ============================== Branches ==============================

    @GetMapping("/branches/new")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String newBranch(@PathVariable String code, Model model) {
        SchoolResponse school = pages.load(code);
        BranchForm form = new BranchForm();
        form.setCountry("India");
        return branchForm(school, form, null, model);
    }

    @PostMapping("/branches")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String createBranch(@PathVariable String code,
                               @Valid @ModelAttribute("form") BranchForm form, BindingResult errors,
                               Model model, RedirectAttributes redirect) {
        SchoolResponse school = pages.load(code);
        if (errors.hasErrors()) {
            return branchForm(school, form, null, model);
        }
        try {
            schoolService.addBranch(school.id(), form.toCreate());
        } catch (BusinessException | DuplicateResourceException ex) {
            model.addAttribute("formError", SchoolPages.messageFor(ex));
            return branchForm(school, form, null, model);
        }
        redirect.addFlashAttribute("flashSuccess", "Branch added.");
        return SchoolPages.redirectTo(school, "branches");
    }

    @GetMapping("/branches/{branchCode}/edit")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String editBranch(@PathVariable String code, @PathVariable String branchCode, Model model) {
        SchoolResponse school = pages.load(code);
        SchoolBranchResponse branch = branchByCode(school, branchCode);
        return branchForm(school, BranchForm.from(branch), branch, model);
    }

    @PostMapping("/branches/{branchCode}")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String updateBranch(@PathVariable String code, @PathVariable String branchCode,
                               @Valid @ModelAttribute("form") BranchForm form, BindingResult errors,
                               Model model, RedirectAttributes redirect) {
        SchoolResponse school = pages.load(code);
        SchoolBranchResponse branch = branchByCode(school, branchCode);
        if (errors.hasErrors()) {
            return branchForm(school, form, branch, model);
        }
        try {
            schoolService.updateBranch(school.id(), branch.id(), form.toUpdate(branch.status()));
        } catch (BusinessException | DuplicateResourceException ex) {
            model.addAttribute("formError", SchoolPages.messageFor(ex));
            return branchForm(school, form, branch, model);
        }
        redirect.addFlashAttribute("flashSuccess", "Branch saved.");
        return SchoolPages.redirectTo(school, "branches");
    }

    @PostMapping("/branches/{branchCode}/status")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String changeBranchStatus(@PathVariable String code, @PathVariable String branchCode,
                                     @RequestParam(required = false) String status,
                                     RedirectAttributes redirect) {
        SchoolResponse school = pages.load(code);
        SchoolBranchResponse branch = branchByCode(school, branchCode);
        BranchStatus target = "ACTIVE".equals(status) ? BranchStatus.ACTIVE
                : "INACTIVE".equals(status) ? BranchStatus.INACTIVE : null;
        if (target == null || target == branch.status()) {
            redirect.addFlashAttribute("flashError", "That branch status change is not allowed.");
            return SchoolPages.redirectTo(school, "branches");
        }
        if (target == BranchStatus.INACTIVE && branch.isMainBranch()) {
            redirect.addFlashAttribute("flashError",
                    "The main branch cannot be deactivated. Make another branch the main branch first.");
            return SchoolPages.redirectTo(school, "branches");
        }
        try {
            schoolService.updateBranch(school.id(), branch.id(), BranchForm.withStatus(branch, target));
        } catch (ResourceNotFoundException ex) {
            redirect.addFlashAttribute("flashError", "That branch no longer exists for this school.");
            return SchoolPages.redirectTo(school, "branches");
        } catch (BusinessException | InvalidStateTransitionException | DuplicateResourceException ex) {
            redirect.addFlashAttribute("flashError", SchoolPages.messageFor(ex));
            return SchoolPages.redirectTo(school, "branches");
        } catch (DataIntegrityViolationException | ConcurrencyFailureException ex) {
            // Expected database refusals (a constraint, or a concurrent change). Details stay in the log.
            log.warn("Branch [{}] of school [{}]: status change to [{}] refused by the database ({})",
                    branch.branchCode(), school.schoolCode(), target, ex.getClass().getSimpleName());
            redirect.addFlashAttribute("flashError",
                    "The branch could not be updated because it was changed at the same time or conflicts with "
                            + "existing data. Please reload the page and try again.");
            return SchoolPages.redirectTo(school, "branches");
        }
        // Anything else is a programming error: it propagates to the generic error page (never shown in detail).
        redirect.addFlashAttribute("flashSuccess",
                target == BranchStatus.ACTIVE ? "Branch activated." : "Branch deactivated.");
        return SchoolPages.redirectTo(school, "branches");
    }

    private String branchForm(SchoolResponse school, BranchForm form, SchoolBranchResponse branch, Model model) {
        model.addAttribute("form", form);
        boolean editing = branch != null;
        return formView(model, school, "branch", editing ? "Edit branch" : "Add branch",
                editing ? branch.branchCode() : null,
                editing ? "/branches/" + branch.branchCode() : "/branches", "branches");
    }

    // ============================== Contacts ==============================

    @GetMapping("/contacts/new")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String newContact(@PathVariable String code, Model model) {
        SchoolResponse school = pages.load(code);
        return contactForm(school, new ContactForm(), null, model);
    }

    @PostMapping("/contacts")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String createContact(@PathVariable String code,
                                @Valid @ModelAttribute("form") ContactForm form, BindingResult errors,
                                Model model, RedirectAttributes redirect) {
        SchoolResponse school = pages.load(code);
        UUID branchId = branchIdFor(school, form.getBranchCode(), errors);
        if (errors.hasErrors()) {
            return contactForm(school, form, null, model);
        }
        try {
            detailService.addContact(school.id(), form.toRequest(branchId));
        } catch (BusinessException | DuplicateResourceException ex) {
            model.addAttribute("formError", SchoolPages.messageFor(ex));
            return contactForm(school, form, null, model);
        }
        redirect.addFlashAttribute("flashSuccess", "Contact added.");
        return SchoolPages.redirectTo(school, "contacts");
    }

    @GetMapping("/contacts/{contactId}/edit")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String editContact(@PathVariable String code, @PathVariable UUID contactId, Model model) {
        SchoolResponse school = pages.load(code);
        SchoolContactResponse contact = detailService.getContacts(school.id()).stream()
                .filter(c -> c.id().equals(contactId)).findFirst().orElseThrow(WebPageNotFoundException::new);
        return contactForm(school, ContactForm.from(contact, branchCodeOf(school, contact.branchId())), contactId, model);
    }

    @PostMapping("/contacts/{contactId}")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String updateContact(@PathVariable String code, @PathVariable UUID contactId,
                                @Valid @ModelAttribute("form") ContactForm form, BindingResult errors,
                                Model model, RedirectAttributes redirect) {
        SchoolResponse school = pages.load(code);
        UUID branchId = branchIdFor(school, form.getBranchCode(), errors);
        if (errors.hasErrors()) {
            return contactForm(school, form, contactId, model);
        }
        try {
            detailService.updateContact(school.id(), contactId, form.toRequest(branchId));
        } catch (ResourceNotFoundException ex) {
            throw new WebPageNotFoundException();
        } catch (BusinessException | DuplicateResourceException ex) {
            model.addAttribute("formError", SchoolPages.messageFor(ex));
            return contactForm(school, form, contactId, model);
        }
        redirect.addFlashAttribute("flashSuccess", "Contact saved.");
        return SchoolPages.redirectTo(school, "contacts");
    }

    @PostMapping("/contacts/{contactId}/delete")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String deleteContact(@PathVariable String code, @PathVariable UUID contactId, RedirectAttributes redirect) {
        SchoolResponse school = pages.load(code);
        return delete(school, "contacts", "Contact deleted.", redirect,
                () -> detailService.deleteContact(school.id(), contactId));
    }

    private String contactForm(SchoolResponse school, ContactForm form, UUID contactId, Model model) {
        model.addAttribute("form", form);
        model.addAttribute("contactTypes", SchoolContactType.values());
        model.addAttribute("branchOptions", branchOptions(school, form.getBranchCode()));
        return formView(model, school, "contact", contactId == null ? "Add contact" : "Edit contact", null,
                contactId == null ? "/contacts" : "/contacts/" + contactId, "contacts");
    }

    // ============================== Addresses ==============================

    @GetMapping("/addresses/new")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String newAddress(@PathVariable String code, Model model) {
        SchoolResponse school = pages.load(code);
        AddressForm form = new AddressForm();
        form.setCountry("India");
        return addressForm(school, form, null, model);
    }

    @PostMapping("/addresses")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String createAddress(@PathVariable String code,
                                @Valid @ModelAttribute("form") AddressForm form, BindingResult errors,
                                Model model, RedirectAttributes redirect) {
        SchoolResponse school = pages.load(code);
        UUID branchId = branchIdFor(school, form.getBranchCode(), errors);
        if (errors.hasErrors()) {
            return addressForm(school, form, null, model);
        }
        try {
            detailService.addAddress(school.id(), form.toRequest(branchId));
        } catch (BusinessException | DuplicateResourceException ex) {
            model.addAttribute("formError", SchoolPages.messageFor(ex));
            return addressForm(school, form, null, model);
        }
        redirect.addFlashAttribute("flashSuccess", "Address added.");
        return SchoolPages.redirectTo(school, "addresses");
    }

    @GetMapping("/addresses/{addressId}/edit")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String editAddress(@PathVariable String code, @PathVariable UUID addressId, Model model) {
        SchoolResponse school = pages.load(code);
        SchoolAddressResponse address = detailService.getAddresses(school.id()).stream()
                .filter(a -> a.id().equals(addressId)).findFirst().orElseThrow(WebPageNotFoundException::new);
        return addressForm(school, AddressForm.from(address, branchCodeOf(school, address.branchId())), addressId, model);
    }

    @PostMapping("/addresses/{addressId}")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String updateAddress(@PathVariable String code, @PathVariable UUID addressId,
                                @Valid @ModelAttribute("form") AddressForm form, BindingResult errors,
                                Model model, RedirectAttributes redirect) {
        SchoolResponse school = pages.load(code);
        UUID branchId = branchIdFor(school, form.getBranchCode(), errors);
        if (errors.hasErrors()) {
            return addressForm(school, form, addressId, model);
        }
        try {
            detailService.updateAddress(school.id(), addressId, form.toRequest(branchId));
        } catch (ResourceNotFoundException ex) {
            throw new WebPageNotFoundException();
        } catch (BusinessException | DuplicateResourceException ex) {
            model.addAttribute("formError", SchoolPages.messageFor(ex));
            return addressForm(school, form, addressId, model);
        }
        redirect.addFlashAttribute("flashSuccess", "Address saved.");
        return SchoolPages.redirectTo(school, "addresses");
    }

    @PostMapping("/addresses/{addressId}/delete")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String deleteAddress(@PathVariable String code, @PathVariable UUID addressId, RedirectAttributes redirect) {
        SchoolResponse school = pages.load(code);
        return delete(school, "addresses", "Address deleted.", redirect,
                () -> detailService.deleteAddress(school.id(), addressId));
    }

    private String addressForm(SchoolResponse school, AddressForm form, UUID addressId, Model model) {
        model.addAttribute("form", form);
        model.addAttribute("addressTypes", SchoolAddressType.values());
        model.addAttribute("branchOptions", branchOptions(school, form.getBranchCode()));
        return formView(model, school, "address", addressId == null ? "Add address" : "Edit address", null,
                addressId == null ? "/addresses" : "/addresses/" + addressId, "addresses");
    }

    // ============================== Boards ==============================

    @GetMapping("/boards/new")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String newBoard(@PathVariable String code, Model model) {
        SchoolResponse school = pages.load(code);
        return boardForm(school, new BoardForm(), null, model);
    }

    @PostMapping("/boards")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String createBoard(@PathVariable String code,
                              @Valid @ModelAttribute("form") BoardForm form, BindingResult errors,
                              Model model, RedirectAttributes redirect) {
        SchoolResponse school = pages.load(code);
        if (errors.hasErrors()) {
            return boardForm(school, form, null, model);
        }
        try {
            detailService.addBoardAffiliation(school.id(), form.toRequest());
        } catch (BusinessException | DuplicateResourceException ex) {
            model.addAttribute("formError", SchoolPages.messageFor(ex));
            return boardForm(school, form, null, model);
        }
        redirect.addFlashAttribute("flashSuccess", "Board affiliation added.");
        return SchoolPages.redirectTo(school, "boards");
    }

    @GetMapping("/boards/{affiliationId}/edit")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String editBoard(@PathVariable String code, @PathVariable UUID affiliationId, Model model) {
        SchoolResponse school = pages.load(code);
        SchoolBoardAffiliationResponse board = detailService.getBoardAffiliations(school.id()).stream()
                .filter(b -> b.id().equals(affiliationId)).findFirst().orElseThrow(WebPageNotFoundException::new);
        return boardForm(school, BoardForm.from(board), affiliationId, model);
    }

    @PostMapping("/boards/{affiliationId}")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String updateBoard(@PathVariable String code, @PathVariable UUID affiliationId,
                              @Valid @ModelAttribute("form") BoardForm form, BindingResult errors,
                              Model model, RedirectAttributes redirect) {
        SchoolResponse school = pages.load(code);
        if (errors.hasErrors()) {
            return boardForm(school, form, affiliationId, model);
        }
        try {
            detailService.updateBoardAffiliation(school.id(), affiliationId, form.toRequest());
        } catch (ResourceNotFoundException ex) {
            throw new WebPageNotFoundException();
        } catch (BusinessException | DuplicateResourceException ex) {
            model.addAttribute("formError", SchoolPages.messageFor(ex));
            return boardForm(school, form, affiliationId, model);
        }
        redirect.addFlashAttribute("flashSuccess", "Board affiliation saved.");
        return SchoolPages.redirectTo(school, "boards");
    }

    @PostMapping("/boards/{affiliationId}/delete")
    @PreAuthorize(SchoolWebAccess.UPDATE)
    public String deleteBoard(@PathVariable String code, @PathVariable UUID affiliationId, RedirectAttributes redirect) {
        SchoolResponse school = pages.load(code);
        return delete(school, "boards", "Board affiliation deleted.", redirect,
                () -> detailService.deleteBoardAffiliation(school.id(), affiliationId));
    }

    private String boardForm(SchoolResponse school, BoardForm form, UUID affiliationId, Model model) {
        model.addAttribute("form", form);
        model.addAttribute("boardTypes", BoardAffiliationType.values());
        model.addAttribute("boardLevels", BoardAffiliationLevel.values());
        model.addAttribute("boardStatuses", BoardAffiliationStatus.values());
        return formView(model, school, "board", affiliationId == null ? "Add board affiliation" : "Edit board affiliation",
                null, affiliationId == null ? "/boards" : "/boards/" + affiliationId, "boards");
    }

    // ============================== Helpers ==============================

    /**
     * @param kind     which field set the shared form template renders
     * @param action   path under the school's URL that the form posts to
     * @param backTab  detail tab the Cancel link returns to
     */
    private String formView(Model model, SchoolResponse school, String kind, String title, String subtitle,
                            String action, String backTab) {
        model.addAttribute("school", school);
        model.addAttribute("kind", kind);
        model.addAttribute("formAction", SchoolPages.detailPath(school, null) + action);
        model.addAttribute("cancelHref", SchoolPages.detailPath(school, backTab));
        model.addAttribute("page", SchoolPages.page(school, title, subtitle != null ? subtitle : school.schoolName(), title));
        return FORM_VIEW;
    }

    private String delete(SchoolResponse school, String tab, String done, RedirectAttributes redirect, Runnable action) {
        try {
            action.run();
            redirect.addFlashAttribute("flashSuccess", done);
        } catch (ResourceNotFoundException ex) {
            redirect.addFlashAttribute("flashError", "That record was not found for this school.");
        } catch (BusinessException | InvalidStateTransitionException ex) {
            redirect.addFlashAttribute("flashError", SchoolPages.messageFor(ex));
        }
        return SchoolPages.redirectTo(school, tab);
    }

    /** Most branches offered in a form's branch dropdown (sorted by name). */
    static final int BRANCH_OPTIONS_LIMIT = 500;

    /**
     * Options of a form's branch dropdown: the school's branches by name (at most
     * {@link #BRANCH_OPTIONS_LIMIT}), always including the currently selected branch, so editing a record
     * never silently drops its branch. Lookups and validation never depend on this list.
     */
    private List<SchoolBranchResponse> branchOptions(SchoolResponse school, String selectedCode) {
        List<SchoolBranchResponse> options = new ArrayList<>(schoolService.getSchoolBranches(school.id(),
                PageRequest.of(0, BRANCH_OPTIONS_LIMIT, Sort.by("branchName").and(Sort.by("branchCode")))).getContent());
        if (selectedCode != null && options.stream().noneMatch(b -> b.branchCode().equals(selectedCode))) {
            schoolService.findBranchByCode(school.id(), selectedCode).ifPresent(options::add);
        }
        return options;
    }

    /** This school's branch with the code from the URL (one scoped query), or a 404 page. */
    private SchoolBranchResponse branchByCode(SchoolResponse school, String branchCode) {
        return schoolService.findBranchByCode(school.id(), branchCode).orElseThrow(WebPageNotFoundException::new);
    }

    /** Code of the record's branch, which must belong to this school; {@code null} when none. */
    private String branchCodeOf(SchoolResponse school, UUID branchId) {
        if (branchId == null) {
            return null;
        }
        try {
            return schoolService.getBranchById(school.id(), branchId).branchCode();
        } catch (ResourceNotFoundException notThisSchools) {
            return null;
        }
    }

    /** The id of this school's branch with the given code; a field error when the code is not one of them. */
    private UUID branchIdFor(SchoolResponse school, String branchCode, BindingResult errors) {
        if (branchCode == null || branchCode.isBlank()) {
            return null;
        }
        return schoolService.findBranchByCode(school.id(), branchCode)
                .map(SchoolBranchResponse::id)
                .orElseGet(() -> {
                    errors.rejectValue("branchCode", "invalid", "Choose one of this school's branches");
                    return null;
                });
    }
}
