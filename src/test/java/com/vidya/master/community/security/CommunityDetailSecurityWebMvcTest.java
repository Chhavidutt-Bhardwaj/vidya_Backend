package com.vidya.master.community.security;

import com.vidya.config.jackson.JacksonConfig;
import com.vidya.master.community.controller.CommunityDetailController;
import com.vidya.master.community.entity.AddressType;
import com.vidya.master.community.entity.BankAccountType;
import com.vidya.master.community.entity.Community;
import com.vidya.master.community.entity.CommunityAddress;
import com.vidya.master.community.entity.CommunityBankDetail;
import com.vidya.master.community.entity.CommunityLoginHistory;
import com.vidya.master.community.entity.CommunityPayroll;
import com.vidya.master.community.entity.CommunityPersonalDetail;
import com.vidya.master.community.entity.CommunityStatus;
import com.vidya.master.community.entity.CommunityType;
import com.vidya.master.community.entity.LoginStatus;
import com.vidya.master.community.entity.PayrollFrequency;
import com.vidya.master.community.repository.*;
import com.vidya.master.community.service.CommunityDetailService;
import com.vidya.security.config.CustomAccessDeniedHandler;
import com.vidya.security.config.CustomAuthenticationEntryPoint;
import com.vidya.security.config.SecurityConfig;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.jwt.JwtTokenProvider;
import com.vidya.security.service.AuthService;
import com.vidya.security.service.PlatformUserDetailsService;
import com.vidya.security.service.TenantAuthorizationService;
import com.vidya.security.session.service.SessionService;
import com.vidya.security.user.PlatformUserDetails;
import com.vidya.tenant.registry.TenantRegistryService;
import com.vidya.web.layout.WebNavigation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Phase A: community detail authorization over real HTTP.
 *
 * <p>The real API security chain (JWT filter, entry point, access-denied handling), method security, the real
 * {@link CommunityDetailService} with its {@link CommunityAccess} rules, the global exception handler and the
 * MVC JSON converter all run. Only the repositories and the database-backed principal and membership lookups
 * are mocked. The membership answer mirrors {@code TenantAuthorizationServiceImpl.isCommunityMember}
 * (platform administrators, or a community account with a membership row), which
 * {@code TenantAuthorizationServiceTest} covers against its own logic. Principals carry the permissions that
 * the V29 role grants give each role.
 */
@WebMvcTest(controllers = CommunityDetailController.class)
@Import({SecurityConfig.class, CustomAuthenticationEntryPoint.class, CustomAccessDeniedHandler.class,
        JacksonConfig.class, CommunityDetailService.class})
class CommunityDetailSecurityWebMvcTest {

    private static final String PAN = "ABCDE1234F";
    private static final String AADHAAR = "123412341234";
    private static final String ACCOUNT = "000111222333";

    private static final Set<String> ALL_COMMUNITY_DETAIL = Set.of(
            "COMMUNITY_PERSONAL_DETAILS_READ", "COMMUNITY_PERSONAL_DETAILS_EDIT",
            "COMMUNITY_PROFESSIONAL_DETAILS_READ", "COMMUNITY_PROFESSIONAL_DETAILS_EDIT",
            "COMMUNITY_ADDRESS_DETAILS_READ", "COMMUNITY_ADDRESS_DETAILS_EDIT",
            "COMMUNITY_BANK_DETAILS_READ", "COMMUNITY_BANK_DETAILS_EDIT", "COMMUNITY_BANK_DETAILS_APPROVE",
            "COMMUNITY_PAYROLL_READ", "COMMUNITY_PAYROLL_EDIT", "COMMUNITY_COMMISSION_READ",
            "COMMUNITY_COMMISSION_EDIT", "COMMUNITY_LOGIN_HISTORY_READ", "COMMUNITY_READ", "COMMUNITY_UPDATE");
    /** V29 grants to COMMUNITY_ADMIN (community detail part). */
    private static final Set<String> COMMUNITY_ADMIN_PERMS = Set.of(
            "COMMUNITY_ADDRESS_DETAILS_EDIT", "COMMUNITY_ADDRESS_DETAILS_READ", "COMMUNITY_BANK_DETAILS_APPROVE",
            "COMMUNITY_BANK_DETAILS_READ", "COMMUNITY_COMMISSION_READ", "COMMUNITY_LOGIN_HISTORY_READ",
            "COMMUNITY_PAYROLL_EDIT", "COMMUNITY_PAYROLL_READ", "COMMUNITY_PERSONAL_DETAILS_EDIT",
            "COMMUNITY_PERSONAL_DETAILS_READ", "COMMUNITY_PROFESSIONAL_DETAILS_EDIT",
            "COMMUNITY_PROFESSIONAL_DETAILS_READ", "COMMUNITY_READ", "COMMUNITY_UPDATE");
    /** V29 grants to COMMUNITY_ROLE_MANAGER (community detail part): reads only. */
    private static final Set<String> ROLE_MANAGER_PERMS = Set.of(
            "COMMUNITY_ADDRESS_DETAILS_READ", "COMMUNITY_BANK_DETAILS_READ", "COMMUNITY_COMMISSION_READ",
            "COMMUNITY_LOGIN_HISTORY_READ", "COMMUNITY_PAYROLL_READ", "COMMUNITY_PERSONAL_DETAILS_READ",
            "COMMUNITY_PROFESSIONAL_DETAILS_READ", "COMMUNITY_READ");

    @Autowired private MockMvc mvc;

    @MockitoBean private CommunityRepository communityRepository;
    @MockitoBean private CommunityPersonalDetailRepository personalRepository;
    @MockitoBean private CommunityProfessionalDetailRepository professionalRepository;
    @MockitoBean private CommunityAddressRepository addressRepository;
    @MockitoBean private CommunityBankDetailRepository bankRepository;
    @MockitoBean private CommunityPayrollRepository payrollRepository;
    @MockitoBean private CommunityCommissionRepository commissionRepository;
    @MockitoBean private CommunityLoginHistoryRepository loginHistoryRepository;
    @MockitoBean private CommunityCommissionLedgerRepository ledgerRepository;
    @MockitoBean private JwtTokenProvider jwtTokenProvider;
    @MockitoBean private SessionService sessionService;
    @MockitoBean private PlatformUserDetailsService userDetailsService;
    @MockitoBean private TenantRegistryService tenantRegistryService;
    /** Named like the production bean, which the rules reference as {@code @tenantAuthorizationService}. */
    @MockitoBean(name = "tenantAuthorizationService") private TenantAuthorizationService tenantAuthorizationService;
    @MockitoBean private AuthService authService;
    @MockitoBean private WebNavigation webNavigation;

    private final Map<UUID, Set<UUID>> memberships = new HashMap<>();
    private UUID communityA;
    private UUID communityB;
    private Community a;
    private CommunityPersonalDetail personalA;

    // Tokens for each kind of principal.
    private String superAdmin;
    private String platformAdmin;
    private String platformStaffBankReader;
    private String platformStaffPayrollReader;
    private String communityAdminA;
    private String roleManagerA;
    private String fieldAgentA;
    private String schoolAdmin;
    private String parent;
    private String student;

    @BeforeEach
    void setUp() {
        communityA = UUID.randomUUID();
        communityB = UUID.randomUUID();
        a = community(communityA, "A");
        Community b = community(communityB, "B");
        when(communityRepository.findById(communityA)).thenReturn(Optional.of(a));
        when(communityRepository.findById(communityB)).thenReturn(Optional.of(b));

        personalA = new CommunityPersonalDetail(a, "Ravi", "Owner", "ravi@a.test", "9999999999",
                LocalDate.of(1980, 1, 1), null, PAN, AADHAAR);
        when(personalRepository.findByCommunityId(communityA)).thenReturn(Optional.of(personalA));
        when(personalRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        CommunityBankDetail bank = new CommunityBankDetail(a, "Bank", ACCOUNT, BankAccountType.SAVINGS,
                "IFSC0000001", "Main", "Ravi", true);
        a.getBankDetails().add(bank); // the cycle that broke entity serialization (V-06)
        when(bankRepository.findByCommunityId(communityA)).thenReturn(List.of(bank));
        when(bankRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        CommunityAddress address = new CommunityAddress(a, AddressType.values()[0], "Line 1", null, null,
                "Delhi", "DL", "110001", "India", true);
        a.getAddresses().add(address);
        when(addressRepository.findByCommunityId(communityA)).thenReturn(List.of(address));
        when(addressRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        CommunityPayroll payroll = new CommunityPayroll(a, PayrollFrequency.values()[0], 1, 1, 30,
                Map.of("base", 1000), null, null, null, LocalDate.of(2026, 1, 1), null);
        when(payrollRepository.findByCommunityId(communityA)).thenReturn(List.of(payroll));
        when(payrollRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(commissionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        CommunityLoginHistory login = new CommunityLoginHistory(a, UUID.randomUUID(), Instant.now(), null,
                "10.0.0.1", "UA", "DESKTOP", "Firefox", "Delhi", LoginStatus.SUCCESS, null, "secret-session-id");
        when(loginHistoryRepository.findByCommunityIdOrderByLoginTimeDesc(communityA)).thenReturn(List.of(login));
        when(ledgerRepository.findByCommunityId(any(), any())).thenReturn(org.springframework.data.domain.Page.empty());

        // Mirrors TenantAuthorizationServiceImpl.isCommunityMember.
        when(tenantAuthorizationService.isCommunityMember(any(), any())).thenAnswer(inv -> {
            Authentication auth = inv.getArgument(0);
            UUID communityId = inv.getArgument(1);
            if (auth == null || communityId == null || !(auth.getPrincipal() instanceof PlatformUserDetails p)) {
                return false;
            }
            if (p.getPlatformRole() != null && p.getPlatformRole().isPlatformAdmin()) {
                return true;
            }
            return p.getScope() == com.vidya.security.access.AccessScope.COMMUNITY
                    && memberships.getOrDefault(p.getUserId(), Set.of()).contains(communityId);
        });

        superAdmin = principal(PlatformRole.PLATFORM_SUPER_ADMIN, ALL_COMMUNITY_DETAIL, null);
        platformAdmin = principal(PlatformRole.PLATFORM_ADMIN,
                Set.of("COMMUNITY_CREATE", "COMMUNITY_READ", "COMMUNITY_UPDATE"), null);
        platformStaffBankReader = principal(PlatformRole.PLATFORM_STAFF, Set.of("COMMUNITY_BANK_DETAILS_READ"), null);
        platformStaffPayrollReader = principal(PlatformRole.PLATFORM_STAFF, Set.of("COMMUNITY_PAYROLL_READ"), null);
        communityAdminA = principal(PlatformRole.COMMUNITY_ADMIN, COMMUNITY_ADMIN_PERMS, communityA);
        roleManagerA = principal(PlatformRole.COMMUNITY_ROLE_MANAGER, ROLE_MANAGER_PERMS, communityA);
        fieldAgentA = principal(PlatformRole.FIELD_AGENT,
                Set.of("ONBOARDING_CREATE", "ONBOARDING_READ", "ONBOARDING_UPDATE", "SCHOOL_READ"), communityA);
        schoolAdmin = principal(PlatformRole.SCHOOL_ADMIN, Set.of("SCHOOL_READ", "USER_READ"), null);
        parent = principal(PlatformRole.PARENT, Set.of("HOMEWORK_READ"), null);
        student = principal(PlatformRole.STUDENT, Set.of("HOMEWORK_READ"), null);
    }

    // ================================================================== authentication

    @Test
    @DisplayName("Anonymous callers get 401 on every endpoint and reach no repository")
    void anonymous401() throws Exception {
        for (String section : List.of("personal", "professional", "addresses", "bank-details", "payroll",
                "commissions", "login-history", "commission-ledger")) {
            assertThat(status(get(url(communityA, section)), null)).as(section).isEqualTo(401);
        }
        assertThat(status(postJson(url(communityA, "bank-details"), bankBody(false)), null)).isEqualTo(401);
        verifyNoInteractions(personalRepository, bankRepository, payrollRepository, loginHistoryRepository);
    }

    // ================================================================== personal (V-01)

    @Test
    @DisplayName("Personal: own-community admin and role manager read masked PAN/Aadhaar; Super Admin also masked")
    void personalReadMasked() throws Exception {
        for (String token : List.of(communityAdminA, roleManagerA, superAdmin)) {
            MvcResult r = call(get(url(communityA, "personal")), token);
            String body = r.getResponse().getContentAsString();
            assertThat(r.getResponse().getStatus()).isEqualTo(200);
            assertThat(body).contains("\"panNumber\":\"******234F\"", "\"aadhaarNumber\":\"********1234\"",
                    "\"contactPersonName\":\"Ravi\"", "\"communityId\":\"" + communityA + "\"")
                    .doesNotContain(PAN, AADHAAR);
        }
    }

    @Test
    @DisplayName("Personal: other community, field agent, platform admin, school staff, parent and student get 403")
    void personalReadDenied() throws Exception {
        // The community admin of A is not a member of B.
        assertThat(status(get(url(communityB, "personal")), communityAdminA)).isEqualTo(403);
        for (String token : List.of(fieldAgentA, platformAdmin, platformStaffBankReader, schoolAdmin, parent, student)) {
            MvcResult r = call(get(url(communityA, "personal")), token);
            assertThat(r.getResponse().getStatus()).isEqualTo(403);
            assertThat(r.getResponse().getContentAsString()).doesNotContain(PAN, AADHAAR);
        }
    }

    @Test
    @DisplayName("Personal: authorization runs before lookup, so a denied caller cannot probe existence (403, not 404)")
    void personalAuthorizationBeforeLookup() throws Exception {
        UUID unknown = UUID.randomUUID();
        assertThat(status(get(url(unknown, "personal")), parent)).isEqualTo(403);
        assertThat(status(get(url(unknown, "personal")), communityAdminA)).isEqualTo(403);
    }

    @Test
    @DisplayName("Personal: profile edits allowed in own community; PAN/Aadhaar left untouched on update")
    void personalEditProfileFields() throws Exception {
        String body = """
                {"contactPersonName":"Ravi K","designation":"Director","alternateEmail":"rk@a.test"}""";
        MvcResult r = call(putJson(url(communityA, "personal"), body), communityAdminA);
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(personalA.getContactPersonName()).isEqualTo("Ravi K");
        assertThat(personalA.getPanNumber()).isEqualTo(PAN);
        assertThat(personalA.getAadhaarNumber()).isEqualTo(AADHAAR);
        assertThat(r.getResponse().getContentAsString()).doesNotContain(PAN, AADHAAR);
    }

    @Test
    @DisplayName("Personal: setting PAN/Aadhaar is refused for everyone (no sensitive-data permission exists)")
    void personalSensitiveWriteRefused() throws Exception {
        String withPan = """
                {"contactPersonName":"X","panNumber":"ZZZZZ9999Z"}""";
        String withAadhaar = """
                {"contactPersonName":"X","aadhaarNumber":"999988887777"}""";
        for (String token : List.of(communityAdminA, superAdmin)) {
            assertThat(status(putJson(url(communityA, "personal"), withPan), token)).isEqualTo(403);
            assertThat(status(putJson(url(communityA, "personal"), withAadhaar), token)).isEqualTo(403);
        }
        when(personalRepository.existsByCommunityId(communityB)).thenReturn(false);
        assertThat(status(postJson(url(communityB, "personal"), withPan), superAdmin)).isEqualTo(403);
        assertThat(personalA.getPanNumber()).isEqualTo(PAN);
        assertThat(personalA.getAadhaarNumber()).isEqualTo(AADHAAR);
        verify(personalRepository, never()).save(any());
    }

    @Test
    @DisplayName("Personal: a masked value sent back fails validation (400) and cannot overwrite the stored value")
    void personalMaskedRoundTripRejected() throws Exception {
        String body = """
                {"contactPersonName":"Ravi","panNumber":"******234F","aadhaarNumber":"********1234"}""";
        assertThat(status(putJson(url(communityA, "personal"), body), communityAdminA)).isEqualTo(400);
        assertThat(personalA.getPanNumber()).isEqualTo(PAN);
        verify(personalRepository, never()).save(any());
    }

    @Test
    @DisplayName("Personal: edits denied for another community, the read-only role manager and non-community users")
    void personalEditDenied() throws Exception {
        String body = """
                {"contactPersonName":"Evil"}""";
        assertThat(status(putJson(url(communityB, "personal"), body), communityAdminA)).isEqualTo(403);
        for (String token : List.of(roleManagerA, fieldAgentA, platformAdmin, schoolAdmin, parent, student)) {
            assertThat(status(putJson(url(communityA, "personal"), body), token)).isEqualTo(403);
        }
        assertThat(personalA.getContactPersonName()).isEqualTo("Ravi");
        verify(personalRepository, never()).save(any());
    }

    // ================================================================== bank (V-01 / V-05 / V-06)

    @Test
    @DisplayName("Bank: platform readers get 200 with masked account numbers and a DTO (no community graph)")
    void bankReadPlatform() throws Exception {
        for (String token : List.of(superAdmin, platformStaffBankReader)) {
            MvcResult r = call(get(url(communityA, "bank-details")), token);
            String body = r.getResponse().getContentAsString();
            assertThat(r.getResponse().getStatus()).isEqualTo(200);
            assertThat(body).contains("\"accountNumber\":\"********2333\"", "\"isPrimary\":true",
                    "\"communityId\":\"" + communityA + "\"").doesNotContain(ACCOUNT, "\"community\":", "bankDetails");
        }
    }

    @Test
    @DisplayName("Bank: community admins (even own community, even holding BANK_DETAILS_READ) and everyone else get 403")
    void bankReadDenied() throws Exception {
        for (String token : List.of(communityAdminA, roleManagerA, fieldAgentA, platformAdmin, schoolAdmin, parent, student)) {
            MvcResult r = call(get(url(communityA, "bank-details")), token);
            assertThat(r.getResponse().getStatus()).isEqualTo(403);
            assertThat(r.getResponse().getContentAsString()).doesNotContain(ACCOUNT);
        }
    }

    @Test
    @DisplayName("Bank: only platform accounts with BANK_DETAILS_EDIT can add; the response is masked")
    void bankWrite() throws Exception {
        when(bankRepository.findByCommunityIdAndIsPrimaryTrue(communityA)).thenReturn(Optional.empty());
        for (String token : List.of(communityAdminA, roleManagerA, platformStaffBankReader, platformAdmin, schoolAdmin, parent)) {
            assertThat(status(postJson(url(communityA, "bank-details"), bankBody(false)), token)).isEqualTo(403);
        }
        verify(bankRepository, never()).save(any());

        MvcResult r = call(postJson(url(communityA, "bank-details"), bankBody(false)), superAdmin);
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        assertThat(r.getResponse().getContentAsString()).contains("\"accountNumber\":\"********9999\"")
                .doesNotContain("111122229999");
    }

    @Test
    @DisplayName("Bank: a second primary account is refused (422); the primary payout account cannot be switched")
    void bankPrimaryProtected() throws Exception {
        when(bankRepository.findByCommunityIdAndIsPrimaryTrue(communityA))
                .thenReturn(Optional.of(a.getBankDetails().iterator().next()));
        MvcResult r = call(postJson(url(communityA, "bank-details"), bankBody(true)), superAdmin);
        assertThat(r.getResponse().getStatus()).isEqualTo(422);
        assertThat(r.getResponse().getContentAsString()).doesNotContain("111122229999", ACCOUNT);
        verify(bankRepository, never()).save(any());

        when(bankRepository.findByCommunityIdAndIsPrimaryTrue(communityA)).thenReturn(Optional.empty());
        assertThat(status(postJson(url(communityA, "bank-details"), bankBody(true)), superAdmin)).isEqualTo(201);
    }

    // ================================================================== payroll and commission (V-05)

    @Test
    @DisplayName("Payroll: own-community members with the permission; platform accounts need membership (admins) too")
    void payroll() throws Exception {
        assertThat(status(get(url(communityA, "payroll")), communityAdminA)).isEqualTo(200);
        assertThat(status(get(url(communityA, "payroll")), roleManagerA)).isEqualTo(200);
        assertThat(status(get(url(communityA, "payroll")), superAdmin)).isEqualTo(200);
        assertThat(status(postJson(url(communityA, "payroll"), payrollBody()), communityAdminA)).isEqualTo(201);

        assertThat(status(get(url(communityB, "payroll")), communityAdminA)).isEqualTo(403);
        assertThat(status(postJson(url(communityB, "payroll"), payrollBody()), communityAdminA)).isEqualTo(403);
        assertThat(status(postJson(url(communityA, "payroll"), payrollBody()), roleManagerA)).isEqualTo(403);
        // A platform account holding the permission but not admitted by membership is still denied.
        assertThat(status(get(url(communityA, "payroll")), platformStaffPayrollReader)).isEqualTo(403);
        for (String token : List.of(fieldAgentA, platformAdmin, schoolAdmin, parent, student)) {
            assertThat(status(get(url(communityA, "payroll")), token)).isEqualTo(403);
            assertThat(status(postJson(url(communityA, "payroll"), payrollBody()), token)).isEqualTo(403);
        }
    }

    @Test
    @DisplayName("Commission: read by own-community members; edit is platform-only (COMMUNITY_COMMISSION_EDIT)")
    void commission() throws Exception {
        assertThat(status(get(url(communityA, "commissions")), communityAdminA)).isEqualTo(200);
        assertThat(status(get(url(communityA, "commission-ledger")), communityAdminA)).isEqualTo(200);
        assertThat(status(get(url(communityB, "commissions")), communityAdminA)).isEqualTo(403);
        assertThat(status(get(url(communityB, "commission-ledger")), communityAdminA)).isEqualTo(403);

        assertThat(status(postJson(url(communityA, "commissions"), commissionBody()), communityAdminA)).isEqualTo(403);
        assertThat(status(postJson(url(communityA, "commissions"), commissionBody()), platformAdmin)).isEqualTo(403);
        assertThat(status(postJson(url(communityA, "commissions"), commissionBody()), superAdmin)).isEqualTo(201);
        for (String token : List.of(fieldAgentA, schoolAdmin, parent, student)) {
            assertThat(status(get(url(communityA, "commissions")), token)).isEqualTo(403);
            assertThat(status(get(url(communityA, "commission-ledger")), token)).isEqualTo(403);
        }
    }

    // ================================================================== address and professional

    @Test
    @DisplayName("Address/professional: read and edit permissions plus the community boundary")
    void addressAndProfessional() throws Exception {
        String address = """
                {"addressType":"%s","addressLine1":"L1","city":"Delhi","state":"DL","pincode":"110001","country":"India"}"""
                .formatted(AddressType.values()[0].name());
        assertThat(status(get(url(communityA, "addresses")), roleManagerA)).isEqualTo(200);
        assertThat(status(postJson(url(communityA, "addresses"), address), communityAdminA)).isEqualTo(201);
        assertThat(status(postJson(url(communityA, "addresses"), address), roleManagerA)).isEqualTo(403);
        assertThat(status(get(url(communityB, "addresses")), communityAdminA)).isEqualTo(403);
        assertThat(status(postJson(url(communityB, "addresses"), address), communityAdminA)).isEqualTo(403);

        assertThat(status(get(url(communityA, "professional")), communityAdminA)).isEqualTo(404); // allowed, none stored
        assertThat(status(get(url(communityB, "professional")), communityAdminA)).isEqualTo(403);
        assertThat(status(postJson(url(communityA, "professional"), "{}"), roleManagerA)).isEqualTo(403);
        for (String token : List.of(fieldAgentA, platformAdmin, schoolAdmin, parent, student)) {
            assertThat(status(get(url(communityA, "addresses")), token)).isEqualTo(403);
            assertThat(status(get(url(communityA, "professional")), token)).isEqualTo(403);
        }
    }

    @Test
    @DisplayName("A communityId in the body cannot move a write to another community")
    void bodyCannotChangeCommunity() throws Exception {
        String address = """
                {"communityId":"%s","community":{"id":"%s"},"addressType":"%s","addressLine1":"L1","city":"C",
                 "state":"S","pincode":"110001","country":"India"}"""
                .formatted(communityB, communityB, AddressType.values()[0].name());
        assertThat(status(postJson(url(communityA, "addresses"), address), communityAdminA)).isEqualTo(201);
        ArgumentCaptor<CommunityAddress> saved = ArgumentCaptor.forClass(CommunityAddress.class);
        verify(addressRepository).save(saved.capture());
        assertThat(saved.getValue().getCommunity().getId()).isEqualTo(communityA);
    }

    // ================================================================== login history (V-09)

    @Test
    @DisplayName("Login history cannot be forged over HTTP, by anyone")
    void loginHistoryForgeDenied() throws Exception {
        for (String token : List.of(superAdmin, communityAdminA, parent)) {
            MvcResult login = call(post(url(communityA, "login-history"))
                    .param("platformUserId", UUID.randomUUID().toString())
                    .contentType(MediaType.APPLICATION_JSON).content("{\"ipAddress\":\"1.2.3.4\"}"), token);
            MvcResult logout = call(post(url(communityA, "login-history/logout"))
                    .param("platformUserId", UUID.randomUUID().toString()).param("sessionId", "s"), token);
            assertThat(login.getResponse().getStatus()).as("record login").isGreaterThanOrEqualTo(400);
            assertThat(logout.getResponse().getStatus()).as("record logout").isGreaterThanOrEqualTo(400);
        }
        verify(loginHistoryRepository, never()).save(any());
    }

    @Test
    @DisplayName("Login history read: permission + own community; the session id is never returned")
    void loginHistoryRead() throws Exception {
        MvcResult r = call(get(url(communityA, "login-history")), communityAdminA);
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(r.getResponse().getContentAsString()).contains("\"ipAddress\":\"10.0.0.1\"")
                .doesNotContain("secret-session-id", "sessionId", "\"community\":");
        assertThat(status(get(url(communityB, "login-history")), communityAdminA)).isEqualTo(403);
        for (String token : List.of(fieldAgentA, platformAdmin, schoolAdmin, parent, student)) {
            assertThat(status(get(url(communityA, "login-history")), token)).isEqualTo(403);
        }
    }

    // ================================================================== helpers

    private String principal(PlatformRole role, Set<String> permissions, UUID memberOf) {
        UUID userId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        String token = "token-" + role.name() + "-" + userId;
        String email = userId + "@vidya.test";
        when(jwtTokenProvider.validateToken(token)).thenReturn(true);
        when(jwtTokenProvider.getUserIdFromToken(token)).thenReturn(userId);
        when(jwtTokenProvider.getSessionIdFromToken(token)).thenReturn(sessionId);
        when(jwtTokenProvider.getEmailFromToken(token)).thenReturn(email);
        when(sessionService.validateAndTouch(sessionId, userId)).thenReturn(true);
        UUID schoolId = role.getScope().isSchoolBound() ? UUID.randomUUID() : null;
        when(userDetailsService.loadPrincipal(email, sessionId)).thenReturn(new PlatformUserDetails(userId, email,
                null, role.name(), schoolId, null,
                permissions.stream().map(SimpleGrantedAuthority::new).collect(Collectors.toList())));
        if (memberOf != null) {
            memberships.computeIfAbsent(userId, k -> new java.util.HashSet<>()).add(memberOf);
        }
        return token;
    }

    private MvcResult call(MockHttpServletRequestBuilder request, String token) throws Exception {
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return mvc.perform(request).andReturn();
    }

    private int status(MockHttpServletRequestBuilder request, String token) throws Exception {
        return call(request, token).getResponse().getStatus();
    }

    private static String url(UUID communityId, String section) {
        return "/api/v1/communities/" + communityId + "/details/" + section;
    }

    private static MockHttpServletRequestBuilder postJson(String url, String body) {
        return post(url).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder putJson(String url, String body) {
        return put(url).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static String bankBody(boolean primary) {
        return """
                {"bankName":"Bank","accountNumber":"111122229999","accountType":"SAVINGS","ifscCode":"IFSC0000002",
                 "branchName":"B","accountHolderName":"Ravi","isPrimary":%s}""".formatted(primary);
    }

    private static String payrollBody() {
        return """
                {"payrollFrequency":"%s","payrollDay":1,"payrollCycleStartDay":1,"payrollCycleEndDay":30,
                 "effectiveFrom":"2026-01-01"}""".formatted(PayrollFrequency.values()[0].name());
    }

    private static String commissionBody() {
        return """
                {"commissionType":"%s","commissionRate":"2.5","commissionBasis":"%s","effectiveFrom":"2026-01-01"}"""
                .formatted(com.vidya.master.community.entity.CommissionType.values()[0].name(),
                        com.vidya.master.community.entity.CommissionBasis.values()[0].name());
    }

    private static Community community(UUID id, String suffix) {
        Community c = new Community("COM-" + suffix, "Community " + suffix, null, CommunityType.PARTNER,
                CommunityStatus.ACTIVE);
        c.setId(id);
        return c;
    }
}
