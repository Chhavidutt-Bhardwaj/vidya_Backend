package com.vidya.web.app.school.form;

import com.vidya.master.school.dto.CreateBranchRequest;
import com.vidya.master.school.dto.SchoolBranchResponse;
import com.vidya.master.school.dto.UpdateBranchRequest;
import com.vidya.master.school.entity.BranchStatus;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

/** Add / edit form for a branch (same rules as {@link CreateBranchRequest}). Status changes have their own action. */
@Getter
@Setter
public class BranchForm {

    @NotBlank(message = "Branch name is required")
    @Size(max = 300, message = "Branch name must not exceed 300 characters")
    private String branchName;

    private boolean mainBranch;

    @Size(max = 255, message = "Address line 1 must not exceed 255 characters")
    private String addressLine1;

    @Size(max = 255, message = "Address line 2 must not exceed 255 characters")
    private String addressLine2;

    @Size(max = 100, message = "City must not exceed 100 characters")
    private String city;

    @Size(max = 100, message = "State must not exceed 100 characters")
    private String state;

    @Size(max = 20, message = "Pincode must not exceed 20 characters")
    private String pincode;

    @Size(max = 100, message = "Country must not exceed 100 characters")
    private String country;

    @Email(message = "Contact email must be valid")
    @Size(max = 255, message = "Contact email must not exceed 255 characters")
    private String contactEmail;

    @Size(max = 20, message = "Contact phone must not exceed 20 characters")
    private String contactPhone;

    public static BranchForm from(SchoolBranchResponse b) {
        BranchForm f = new BranchForm();
        f.branchName = b.branchName();
        f.mainBranch = b.isMainBranch();
        f.addressLine1 = b.addressLine1();
        f.addressLine2 = b.addressLine2();
        f.city = b.city();
        f.state = b.state();
        f.pincode = b.pincode();
        f.country = b.country();
        f.contactEmail = b.contactEmail();
        f.contactPhone = b.contactPhone();
        return f;
    }

    public CreateBranchRequest toCreate() {
        return new CreateBranchRequest(branchName, mainBranch, addressLine1, addressLine2, city, state, pincode,
                country, contactEmail, contactPhone);
    }

    /** Keeps the branch's current status: status is changed only through activate / deactivate. */
    public UpdateBranchRequest toUpdate(BranchStatus currentStatus) {
        return new UpdateBranchRequest(branchName, mainBranch, addressLine1, addressLine2, city, state, pincode,
                country, contactEmail, contactPhone, currentStatus);
    }

    /** The same details with a new status (used by activate / deactivate). */
    public static UpdateBranchRequest withStatus(SchoolBranchResponse b, BranchStatus status) {
        return from(b).toUpdate(status);
    }
}
