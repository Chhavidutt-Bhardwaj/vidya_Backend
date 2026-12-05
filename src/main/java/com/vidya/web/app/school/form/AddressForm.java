package com.vidya.web.app.school.form;

import com.vidya.master.school.dto.SchoolAddressRequest;
import com.vidya.master.school.dto.SchoolAddressResponse;
import com.vidya.master.school.entity.SchoolAddressType;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.UUID;

/** Add / edit form for a school address (same rules as {@link SchoolAddressRequest}). */
@Getter
@Setter
public class AddressForm {

    private String branchCode;

    @NotNull(message = "Address type is required")
    private SchoolAddressType addressType;

    @NotBlank(message = "Address line 1 is required")
    @Size(max = 255, message = "Address line 1 must not exceed 255 characters")
    private String addressLine1;

    @Size(max = 255, message = "Address line 2 must not exceed 255 characters")
    private String addressLine2;

    @NotBlank(message = "City is required")
    @Size(max = 100, message = "City must not exceed 100 characters")
    private String city;

    @NotBlank(message = "State is required")
    @Size(max = 100, message = "State must not exceed 100 characters")
    private String state;

    @NotBlank(message = "Pincode is required")
    @Size(max = 20, message = "Pincode must not exceed 20 characters")
    private String pincode;

    @Size(max = 100, message = "Country must not exceed 100 characters")
    private String country;

    @Size(max = 200, message = "Landmark must not exceed 200 characters")
    private String landmark;

    @DecimalMin(value = "-90", message = "Latitude must be between -90 and 90")
    @DecimalMax(value = "90", message = "Latitude must be between -90 and 90")
    private BigDecimal latitude;

    @DecimalMin(value = "-180", message = "Longitude must be between -180 and 180")
    @DecimalMax(value = "180", message = "Longitude must be between -180 and 180")
    private BigDecimal longitude;

    private boolean primary;

    public static AddressForm from(SchoolAddressResponse a, String branchCode) {
        AddressForm f = new AddressForm();
        f.branchCode = branchCode;
        f.addressType = a.addressType();
        f.addressLine1 = a.addressLine1();
        f.addressLine2 = a.addressLine2();
        f.city = a.city();
        f.state = a.state();
        f.pincode = a.pincode();
        f.country = a.country();
        f.landmark = a.landmark();
        f.latitude = a.latitude();
        f.longitude = a.longitude();
        f.primary = a.isPrimary();
        return f;
    }

    public SchoolAddressRequest toRequest(UUID branchId) {
        return new SchoolAddressRequest(branchId, addressType, addressLine1, addressLine2, city, state, pincode,
                country, landmark, latitude, longitude, primary);
    }
}
