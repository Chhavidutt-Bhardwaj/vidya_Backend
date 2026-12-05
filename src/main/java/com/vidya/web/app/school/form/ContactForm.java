package com.vidya.web.app.school.form;

import com.vidya.master.school.dto.SchoolContactRequest;
import com.vidya.master.school.dto.SchoolContactResponse;
import com.vidya.master.school.entity.SchoolContactType;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

import java.util.UUID;

/**
 * Add / edit form for a school contact (same rules as {@link SchoolContactRequest}). The branch is chosen
 * by branch code and resolved to the school's own branch on the server.
 */
@Getter
@Setter
public class ContactForm {

    private String branchCode;

    @NotNull(message = "Contact type is required")
    private SchoolContactType contactType;

    @NotBlank(message = "Full name is required")
    @Size(max = 200, message = "Full name must not exceed 200 characters")
    private String fullName;

    @Size(max = 100, message = "Designation must not exceed 100 characters")
    private String designation;

    @NotBlank(message = "Email is required")
    @Email(message = "Email must be valid")
    @Size(max = 255, message = "Email must not exceed 255 characters")
    private String email;

    @NotBlank(message = "Phone number is required")
    @Size(max = 20, message = "Phone must not exceed 20 characters")
    private String phone;

    @Size(max = 20, message = "Alternate phone must not exceed 20 characters")
    private String alternatePhone;

    private boolean primary;

    public static ContactForm from(SchoolContactResponse c, String branchCode) {
        ContactForm f = new ContactForm();
        f.branchCode = branchCode;
        f.contactType = c.contactType();
        f.fullName = c.fullName();
        f.designation = c.designation();
        f.email = c.email();
        f.phone = c.phone();
        f.alternatePhone = c.alternatePhone();
        f.primary = c.isPrimary();
        return f;
    }

    public SchoolContactRequest toRequest(UUID branchId) {
        return new SchoolContactRequest(branchId, contactType, fullName, designation, email, phone, alternatePhone, primary);
    }
}
