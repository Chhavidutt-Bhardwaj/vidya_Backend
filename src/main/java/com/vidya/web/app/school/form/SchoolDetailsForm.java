package com.vidya.web.app.school.form;

import com.vidya.master.school.dto.SchoolResponse;
import com.vidya.master.school.dto.UpdateSchoolRequest;
import com.vidya.master.school.entity.SchoolBoard;
import com.vidya.master.school.entity.SchoolType;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

/** Edit form for a school's core details (same rules as {@link UpdateSchoolRequest}). */
@Getter
@Setter
public class SchoolDetailsForm {

    @NotBlank(message = "School name is required")
    @Size(max = 300, message = "School name must not exceed 300 characters")
    private String schoolName;

    @Size(max = 300, message = "Legal name must not exceed 300 characters")
    private String legalName;

    @Size(max = 100, message = "Registration number must not exceed 100 characters")
    private String registrationNumber;

    private SchoolBoard board;

    private SchoolType schoolType;

    @NotBlank(message = "School email is required")
    @Email(message = "School email must be valid")
    @Size(max = 255, message = "Email must not exceed 255 characters")
    private String email;

    @Size(max = 20, message = "Phone must not exceed 20 characters")
    private String phone;

    @Size(max = 500, message = "Website must not exceed 500 characters")
    @Pattern(regexp = "^$|^(?i)https?://\\S+$", message = "Website must start with http:// or https://")
    private String website;

    public static SchoolDetailsForm from(SchoolResponse s) {
        SchoolDetailsForm f = new SchoolDetailsForm();
        f.schoolName = s.schoolName();
        f.legalName = s.legalName();
        f.registrationNumber = s.registrationNumber();
        f.board = s.board();
        f.schoolType = s.schoolType();
        f.email = s.email();
        f.phone = s.phone();
        f.website = s.website();
        return f;
    }

    public UpdateSchoolRequest toRequest() {
        return new UpdateSchoolRequest(schoolName, legalName, registrationNumber, board, schoolType, email, phone, website);
    }
}
