package com.vidya.master.school.service;

import com.vidya.master.school.dto.CompleteSchoolProfileRequest;
import com.vidya.master.school.dto.CompleteSchoolProfileResponse;
import com.vidya.master.school.dto.SchoolAddressRequest;
import com.vidya.master.school.dto.SchoolAddressResponse;
import com.vidya.master.school.dto.SchoolBoardAffiliationRequest;
import com.vidya.master.school.dto.SchoolBoardAffiliationResponse;
import com.vidya.master.school.dto.SchoolContactRequest;
import com.vidya.master.school.dto.SchoolContactResponse;
import com.vidya.master.school.dto.SchoolDocumentRequest;
import com.vidya.master.school.dto.SchoolDocumentResponse;

import com.vidya.master.school.security.SchoolAccess;
import org.springframework.security.access.prepost.PreAuthorize;

import java.util.List;
import java.util.UUID;

/**
 * Contacts, addresses, boards, documents and the complete profile of one school.
 *
 * <p><b>Authorization is enforced here</b> (method security on every method, rules in
 * {@link SchoolAccess}), so no caller can bypass it. Every method takes the school id first.
 */
public interface SchoolDetailService {

    // Contacts
    @PreAuthorize(SchoolAccess.UPDATE_DETAILS)
    SchoolContactResponse addContact(UUID schoolId, SchoolContactRequest request);
    @PreAuthorize(SchoolAccess.READ_ONE)
    List<SchoolContactResponse> getContacts(UUID schoolId);
    @PreAuthorize(SchoolAccess.UPDATE_DETAILS)
    SchoolContactResponse updateContact(UUID schoolId, UUID contactId, SchoolContactRequest request);
    @PreAuthorize(SchoolAccess.UPDATE_DETAILS)
    void deleteContact(UUID schoolId, UUID contactId);

    // Addresses
    @PreAuthorize(SchoolAccess.UPDATE_DETAILS)
    SchoolAddressResponse addAddress(UUID schoolId, SchoolAddressRequest request);
    @PreAuthorize(SchoolAccess.READ_ONE)
    List<SchoolAddressResponse> getAddresses(UUID schoolId);
    @PreAuthorize(SchoolAccess.UPDATE_DETAILS)
    SchoolAddressResponse updateAddress(UUID schoolId, UUID addressId, SchoolAddressRequest request);
    @PreAuthorize(SchoolAccess.UPDATE_DETAILS)
    void deleteAddress(UUID schoolId, UUID addressId);

    // Educational Boards (CBSE, HBSE, ICSE, IB, etc.)
    @PreAuthorize(SchoolAccess.UPDATE_DETAILS)
    SchoolBoardAffiliationResponse addBoardAffiliation(UUID schoolId, SchoolBoardAffiliationRequest request);
    @PreAuthorize(SchoolAccess.READ_ONE)
    List<SchoolBoardAffiliationResponse> getBoardAffiliations(UUID schoolId);
    @PreAuthorize(SchoolAccess.UPDATE_DETAILS)
    SchoolBoardAffiliationResponse updateBoardAffiliation(UUID schoolId, UUID affiliationId, SchoolBoardAffiliationRequest request);
    @PreAuthorize(SchoolAccess.UPDATE_DETAILS)
    void deleteBoardAffiliation(UUID schoolId, UUID affiliationId);

    // Compliance Documents & Certificates
    @PreAuthorize(SchoolAccess.UPDATE_DETAILS)
    SchoolDocumentResponse addDocument(UUID schoolId, SchoolDocumentRequest request);
    @PreAuthorize(SchoolAccess.READ_ONE)
    List<SchoolDocumentResponse> getDocuments(UUID schoolId);
    @PreAuthorize(SchoolAccess.VERIFY_DOCUMENTS + " and #p2 == principal.userId")
    SchoolDocumentResponse verifyDocument(UUID schoolId, UUID documentId, UUID verifiedByUserId);
    @PreAuthorize(SchoolAccess.VERIFY_DOCUMENTS + " and #p2 == principal.userId")
    SchoolDocumentResponse rejectDocument(UUID schoolId, UUID documentId, UUID rejectedByUserId, String reason);
    @PreAuthorize(SchoolAccess.UPDATE_DETAILS)
    void deleteDocument(UUID schoolId, UUID documentId);

    // Complete Aggregated 360 Profile
    @PreAuthorize(SchoolAccess.READ_ONE)
    CompleteSchoolProfileResponse getCompleteSchoolProfile(UUID schoolId);
    @PreAuthorize(SchoolAccess.UPDATE_DETAILS)
    CompleteSchoolProfileResponse saveCompleteSchoolProfile(UUID schoolId, CompleteSchoolProfileRequest request);
}
