package com.raghunath.hotelview.service.restaurantandinstantadmin;

import com.raghunath.hotelview.dto.restaurantandinstant.*;
import com.raghunath.hotelview.entity.restaurantandinstant.*;
import com.raghunath.hotelview.repository.restaurantandinstant.*;
import com.raghunath.hotelview.security.JwtUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.mongodb.core.FindAndModifyOptions;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
@RequiredArgsConstructor
public class AdminAuthService {

    private final AdminRepository adminRepository;
    private final AdminRefreshTokenRepository adminRefreshTokenRepository;
    private final JwtUtil jwtUtil;
    private final BCryptPasswordEncoder passwordEncoder;
    private final PlanRepository planRepository;
    private final HotelViewDetailsService hotelViewDetailsService;
    private final CustomerDetailsRepository customerDetailsRepository;
    private final UserPaymentSubmissionRepository userPaymentSubmissionRepository;

    @Autowired
    private MongoTemplate mongoTemplate;

    private LocalDateTime getNowIST() {
        return ZonedDateTime.now(ZoneId.of("Asia/Kolkata")).toLocalDateTime();
    }

    private static final java.util.Set<String> ALLOWED_USER_TYPES = java.util.Set.of("RESTAURANT", "INSTANT", "BUYANDSELL");

    /**
     * 🌟 NEW: validates the raw userType string from a request and returns its
     * normalized (uppercase) canonical form. Throws if missing/blank or not one
     * of the allowed values.
     */
    private String normalizeUserType(String rawUserType, String contextLabel) {
        if (rawUserType == null || rawUserType.trim().isEmpty()) {
            throw new RuntimeException(contextLabel + ": userType is required (\"Restaurant\" or \"Instant\").");
        }
        String normalized = rawUserType.trim().toUpperCase();
        if (!ALLOWED_USER_TYPES.contains(normalized)) {
            throw new RuntimeException(contextLabel + ": userType must be either \"Restaurant\" or \"Instant\".");
        }
        return normalized;
    }

    public LoginResponse login(LoginRequest request) {
        Admin admin = adminRepository.findByMobile(request.getMobile())
                .orElseThrow(() -> new RuntimeException("Admin not found"));

        // 1. STEP ONE: Check Administrative Approval
        if (!admin.isApproved()) {
            throw new RuntimeException("Your account is not Approved. Contact Support Team!");
        }

        // 2. STEP TWO: Check Operational Active Status
        if (!admin.isActive()) {
            throw new RuntimeException("Your account is not currently Active. Contact Support Team");
        }

        String requestedUserType = normalizeUserType(request.getUserType(), "Login");
        String storedUserType = admin.getUserType() != null ? admin.getUserType().trim().toUpperCase() : null;

        if (storedUserType == null || !storedUserType.equals(requestedUserType)) {
            throw new RuntimeException("Invalid credentials for the selected account type.");
        }

        // 3. STEP THREE: Password check (Only evaluated if account is approved and active)
        if (!passwordEncoder.matches(request.getPassword(), admin.getPassword())) {
            throw new RuntimeException("Invalid password");
        }

        // 4. STEP FOUR: Check Subscription Status (Sets flag, doesn't block access)
        boolean isExpired = getNowIST().isAfter(admin.getSubscriptionExpiry());

        // SMART SESSION MANAGEMENT
        List<AdminRefreshToken> activeSessions = adminRefreshTokenRepository.findByUserIdOrderByCreatedAtAsc(admin.getHotelId());
        int allowedLogins = (admin.getMaxLogins() > 0) ? admin.getMaxLogins() : 1;

        if (activeSessions.size() >= allowedLogins) {
            AdminRefreshToken oldestSession = activeSessions.get(0);
            adminRefreshTokenRepository.delete(oldestSession);
        }

        // Pass the isExpired flag to performLogin so it reaches the DTO
        return performLogin(admin, isExpired ? "Plan Expired. Read-only mode active." : "Login successful", isExpired);
    }

    public LoginResponse register(RegisterRequest request) {
        // 1. Core Account Validations
        if (!request.getPassword().equals(request.getConfirmPassword())) {
            throw new RuntimeException("Passwords do not match!");
        }

        if (adminRepository.findByMobile(request.getMobile()).isPresent()) {
            throw new RuntimeException("Account already exists. Please login.");
        }

        String normalizedUserType = normalizeUserType(request.getUserType(), "Registration");

        // 2. Strict Compliance Acceptance Guards
        if (request.getPrivacyPolicy() == null || !"accepted".equalsIgnoreCase(request.getPrivacyPolicy().trim())) {
            throw new RuntimeException("Registration Blocked: The Privacy Policy must be explicitly accepted.");
        }

        if (request.getTermsAndConditions() == null || !"accepted".equalsIgnoreCase(request.getTermsAndConditions().trim())) {
            throw new RuntimeException("Registration Blocked: The Terms and Conditions must be explicitly accepted.");
        }

        // 🌟 3. NEW: DYNAMIC DATABASE LEGAL VERSION CROSS-CHECK VERIFICATION
        // A. Fetch current database Privacy Policy version string metadata
        org.springframework.data.mongodb.core.query.Query privacyQuery =
                new org.springframework.data.mongodb.core.query.Query(
                        org.springframework.data.mongodb.core.query.Criteria.where("doc_type").is("PRIVACY_POLICY")
                );
        org.bson.Document dbPrivacyDoc = mongoTemplate.findOne(privacyQuery, org.bson.Document.class, "hotelview_details");

        if (dbPrivacyDoc == null || !dbPrivacyDoc.containsKey("version")) {
            throw new RuntimeException("System Error: Reference Privacy Policy tracking master metadata missing.");
        }
        String expectedPrivacyVersion = dbPrivacyDoc.getString("version");

        if (!expectedPrivacyVersion.equals(request.getPrivacyPolicyVersion())) {
            throw new RuntimeException("Registration Blocked: Privacy Policy version mismatch.");
        }

        // B. Fetch current database Terms & Conditions version string metadata
        org.springframework.data.mongodb.core.query.Query termsQuery =
                new org.springframework.data.mongodb.core.query.Query(
                        org.springframework.data.mongodb.core.query.Criteria.where("doc_type").is("TERMS_AND_CONDITIONS")
                );
        org.bson.Document dbTermsDoc = mongoTemplate.findOne(termsQuery, org.bson.Document.class, "hotelview_details");

        if (dbTermsDoc == null || !dbTermsDoc.containsKey("version")) {
            throw new RuntimeException("System Error: Reference Terms and Conditions tracking master metadata missing.");
        }
        String expectedTermsVersion = dbTermsDoc.getString("version");

        if (!expectedTermsVersion.equals(request.getTermsAndConditionsVersion())) {
            throw new RuntimeException("Registration Blocked: Terms & Conditions version mismatch.");
        }

        // 4. Set Start and Expiry (IST Timeline Loops)
        java.time.LocalDateTime now = getNowIST();
        java.time.LocalDateTime subscriptionExpiry = now.plusDays(7);

        // 5. Generate Incremental Hotel ID using the sequence method
        String incrementalHotelId = generateIncrementalHotelId();

        // 6. Create and Save New Admin Document Workspace
        Admin newAdmin = Admin.builder()
                .name(request.getName())
                .mobile(request.getMobile())
                .password(passwordEncoder.encode(request.getPassword()))
                .hotelId(incrementalHotelId)
                .userType(normalizedUserType)
                .isApproved(true)
                .isActive(true)
                .subscriptionStart(now)
                .subscriptionExpiry(subscriptionExpiry)
                .planType("Free Tier")
                .maxLogins(1)

                // Save confirmed, verified database matching versions
                .privacyPolicyStatus("accepted (" + expectedPrivacyVersion + ")")
                .privacyPolicySignedAt(now)

                .termsAndConditionsStatus("accepted (" + expectedTermsVersion + ")")
                .termsSignedAt(now)
                .build();

        Admin savedAdmin = adminRepository.save(newAdmin);

        return performLogin(savedAdmin, "Registration successful", false);
    }

    /**
     * Atomic sequence generator for Hotel IDs
     * Logic: Increments 'seq' in 'database_counters' collection
     */
    private String generateIncrementalHotelId() {
        Query query = new Query(Criteria.where("_id").is("hotel_id_sequence"));
        Update update = new Update().inc("seq", 1);

        DatabaseCounter counter = mongoTemplate.findAndModify(
                query,
                update,
                FindAndModifyOptions.options().returnNew(true).upsert(true),
                DatabaseCounter.class
        );

        long sequence = (counter != null) ? counter.getSeq() : 1;

        return String.format("HOTEL%05d", sequence);
    }

    private LoginResponse performLogin(Admin admin, String message, boolean isExpired) {

        // FIXED: admin.getId() as subject, admin.getHotelId() as hotelId claim
        String accessToken = jwtUtil.generateAccessToken(
                admin.getId(),        // ← MongoDB _id as subject
                admin.getHotelId(),   // ← hotelId as claim
                "ADMIN",
                admin.getUserType()
        );
        String refreshToken = jwtUtil.generateRefreshToken(
                admin.getId(),        // ← MongoDB _id as subject
                admin.getHotelId(),   // ← hotelId as claim
                "ADMIN",
                admin.getUserType()
        );

        AdminRefreshToken adminToken = AdminRefreshToken.builder()
                .userId(admin.getHotelId())
                .token(refreshToken)
                .expiryDate(getNowIST().plusDays(7))
                .build();

        adminRefreshTokenRepository.save(adminToken);

        return LoginResponse.builder()
                .message(message)
                .adminId(admin.getId())
                .hotelId(admin.getHotelId())
                .accessToken(accessToken)
                .refreshToken(refreshToken)
                .name(admin.getName())
                .mobile(admin.getMobile())
                .alternateMobile(admin.getAlternateMobile())
                .email(admin.getEmail())
                .restaurantUpi(admin.getRestaurantUpi())
                .restaurantName(admin.getRestaurantName())
                .address(admin.getAddress())
                .isPlanExpired(isExpired)
                .userType(admin.getUserType())
                .expiryDate(admin.getSubscriptionExpiry() != null
                        ? admin.getSubscriptionExpiry()
                        .format(DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm:ss"))
                        : "N/A")
                .build();
    }

    public AdminProfileDTO getProfile(String hotelId) {
        Admin admin = adminRepository.findByHotelId(hotelId)
                .orElseThrow(() -> new RuntimeException("Admin profile not found"));

        return AdminProfileDTO.builder()
                .id(admin.getId())
                .name(admin.getName())
                .mobile(admin.getMobile())
                .alternateMobile(admin.getAlternateMobile())
                .email(admin.getEmail())
                .restaurantUpi(admin.getRestaurantUpi())
                .address(admin.getAddress())
                .subscriptionExpiry(admin.getSubscriptionExpiry() != null
                        ? admin.getSubscriptionExpiry()
                        .format(DateTimeFormatter.ofPattern("dd-MM-yyyy"))
                        : "N/A")
                .build();
    }


    public String updateProfile(String hotelId, AdminProfileDTO updates) {

        Admin admin = adminRepository.findByHotelId(hotelId)
                .orElseThrow(() ->
                        new RuntimeException("Admin profile not found"));

        // Update only the fields provided in the request
        if (updates.getName() != null) {
            admin.setName(updates.getName());
        }

        if (updates.getAlternateMobile() != null) {
            admin.setAlternateMobile(updates.getAlternateMobile());
        }

        if (updates.getEmail() != null) {
            admin.setEmail(updates.getEmail());
        }

        if (updates.getRestaurantUpi() != null) {
            admin.setRestaurantUpi(updates.getRestaurantUpi());
        }

        if (updates.getAddress() != null) {
            admin.setAddress(updates.getAddress());
        }

        adminRepository.save(admin);

        return "Profile updated successfully";
    }


    // Inside AdminService.java

    public BusinessDetailsDTO getBusinessDetails(String hotelId) {
        Admin admin = adminRepository.findByHotelId(hotelId)
                .orElseThrow(() -> new RuntimeException("Admin not found with ID: " + hotelId));

        return mapToDTO(admin);
    }

    @CacheEvict(value = "dashboardStatsCache", key = "#hotelId")
    public BusinessDetailsDTO updateBusinessDetails(
            String hotelId,
            BusinessDetailsDTO updates
    ) {
        Admin admin = adminRepository.findByHotelId(hotelId)
                .orElseThrow(() ->
                        new RuntimeException(
                                "Admin not found with ID: " + hotelId
                        )
                );

        // Update only fields provided in the request
        if (updates.getRestaurantName() != null) {
            admin.setRestaurantName(updates.getRestaurantName());
        }

        if (updates.getRestaurantAddress() != null) {
            admin.setRestaurantAddress(updates.getRestaurantAddress());
        }

        if (updates.getRestaurantContact() != null) {
            admin.setRestaurantContact(updates.getRestaurantContact());
        }

        if (updates.getEmail() != null) {
            admin.setEmail(updates.getEmail());
        }

        if (updates.getRestaurantLogo() != null) {
            admin.setRestaurantLogo(updates.getRestaurantLogo());
        }

        if (updates.getRestaurantUpi() != null) {
            admin.setRestaurantUpi(updates.getRestaurantUpi());
        }

        if (updates.getGstNumber() != null) {
            admin.setGstNumber(updates.getGstNumber());
        }

        if (updates.getGstTaxMode() != null) {
            admin.setGstTaxMode(updates.getGstTaxMode());
        }

        if (updates.getGstDetails() != null) {
            admin.setGstDetails(updates.getGstDetails());
        }

        if (updates.getFssaiNumber() != null) {
            admin.setFssaiNumber(updates.getFssaiNumber());
        }

        if (updates.getBankAccounts() != null) {
            admin.setBankAccounts(
                    updates.getBankAccounts().stream()
                            .map(account -> BankAccount.builder()
                                    .bankName(account.getBankName())
                                    .accountNumber(account.getAccountNumber())
                                    .ifscCode(account.getIfscCode())
                                    .build())
                            .toList()
            );
        }

        // Do not update planType here

        Admin savedAdmin = adminRepository.save(admin);

        return mapToDTO(savedAdmin);
    }

    public String submitPaymentProof(String url, String name, String address, String hotelId) {
        ZonedDateTime nowIST = ZonedDateTime.now(ZoneId.of("Asia/Kolkata"));

        UserPaymentSubmission submission = UserPaymentSubmission.builder()
                .hotelId(hotelId)
                .name(name)
                .address(address)
                .screenshotUrl(url)
                .submissionDate(nowIST.format(DateTimeFormatter.ISO_LOCAL_DATE))
                .submissionTime(nowIST.format(DateTimeFormatter.ofPattern("HH:mm:ss")))
                .createdAt(nowIST.toLocalDateTime()) // IST time
                .status("PENDING")
                .build();

        userPaymentSubmissionRepository.save(submission);

        return "congratulations you have successfully submitted your payment details we will shortly verify your details and upgrade your plan within few hours";
    }

    public Map<String, Object> getPaymentStatus(String hotelId) {

        Optional<UserPaymentSubmission> submission =
                userPaymentSubmissionRepository.findTopByHotelIdOrderByIdDesc(hotelId);

        if (submission.isEmpty()) {
            return Map.of(
                    "exists", false,
                    "message", "No payment submission found"
            );
        }

        UserPaymentSubmission s = submission.get();

        return Map.of(
                "exists", true,
                "hotelId", s.getHotelId() != null ? s.getHotelId() : "",
                "name", s.getName() != null ? s.getName() : "",
                "address", s.getAddress() != null ? s.getAddress() : "",
                "screenshotUrl", s.getScreenshotUrl() != null ? s.getScreenshotUrl() : "",
                "submissionDate", s.getSubmissionDate() != null ? s.getSubmissionDate() : "",
                "submissionTime", s.getSubmissionTime() != null ? s.getSubmissionTime() : "",
                "status", s.getStatus() != null ? s.getStatus() : "PENDING"
        );
    }

    public String getGreetingForAdmin(String hotelId) {
        Admin admin = adminRepository.findByHotelId(hotelId)
                .orElseThrow(() -> new RuntimeException("Admin not found"));

        // Return personal greeting if set
        if (admin.getGreeting() != null && !admin.getGreeting().isEmpty()) {
            return admin.getGreeting();
        }

        // Fetch global greeting from hotelview_details collection
        Query q = new Query(Criteria.where("section_name").is("greetings_config")
                .and("is_active").is(true));

        org.bson.Document doc = mongoTemplate.findOne(q, org.bson.Document.class, "hotelview_details");

        if (doc != null && doc.getString("greetingsMessage") != null) {
            return doc.getString("greetingsMessage");
        }

        // Hardcoded fallback
        return "Welcome! We hope you have a wonderful experience.";
    }

    public String deletePersonalGreeting(String hotelId) {
        Admin admin = adminRepository.findByHotelId(hotelId)
                .orElseThrow(() -> new RuntimeException("Admin not found"));

        admin.setGreeting(null);
        adminRepository.save(admin);
        return "Personal greeting removed. Global greeting will be used.";
    }

    private BusinessDetailsDTO mapToDTO(Admin admin) {
        return BusinessDetailsDTO.builder()
                .restaurantName(admin.getRestaurantName())
                .restaurantAddress(admin.getRestaurantAddress())
                .restaurantContact(admin.getRestaurantContact())
                .email(admin.getEmail())
                .restaurantLogo(admin.getRestaurantLogo())
                .restaurantUpi(admin.getRestaurantUpi())
                .planType(admin.getPlanType())
                .gstNumber(admin.getGstNumber())
                .gstDetails(admin.getGstDetails())
                .gstTaxMode(admin.getGstTaxMode())
                .fssaiNumber(admin.getFssaiNumber())
                .bankAccounts(
                        admin.getBankAccounts() == null
                                ? new ArrayList<>()
                                : admin.getBankAccounts().stream()
                                .map(account -> BankAccountDTO.builder()
                                        .bankName(account.getBankName())
                                        .accountNumber(account.getAccountNumber())
                                        .ifscCode(account.getIfscCode())
                                        .build())
                                .toList()
                )
                .build();
    }

    public Map<String, Object> refreshAdminToken(String oldRefreshToken) {
        AdminRefreshToken storedToken = adminRefreshTokenRepository.findByToken(oldRefreshToken.trim())
                .orElseThrow(() -> new RuntimeException("Session revoked or invalid."));

        String hotelId = jwtUtil.extractHotelId(oldRefreshToken);
        Admin admin = adminRepository.findByHotelId(hotelId)
                .orElseThrow(() -> new RuntimeException("Admin not found"));

        // Check status for frontend visibility
        boolean isExpired = getNowIST().isAfter(admin.getSubscriptionExpiry());

        // 🚀 FIXED: Pass admin.getId() as the userId/Subject parameter instead of hotelId!
        String newAccess = jwtUtil.generateAccessToken(admin.getId(), hotelId, "ADMIN", admin.getUserType());
        String newRefresh = jwtUtil.generateRefreshToken(admin.getId(), hotelId, "ADMIN", admin.getUserType());

        // Update existing document
        storedToken.setToken(newRefresh);
        storedToken.setExpiryDate(getNowIST().plusDays(7));
        adminRefreshTokenRepository.save(storedToken);

        // Return as Object map to include the boolean flag
        return Map.of(
                "accessToken", newAccess,
                "refreshToken", newRefresh,
                "isPlanExpired", isExpired
        );
    }

    // Inside AdminAuthService.java
    public void updatePlatformId(String hotelId, PlatformConfigRequest request) {
        Admin admin = adminRepository.findByHotelId(hotelId)
                .orElseThrow(() -> new RuntimeException("Admin not found"));

        // 1. Initialize maps if they are null (safety check)
        if (admin.getPlatformIds() == null) admin.setPlatformIds(new HashMap<>());
        if (admin.getIntegrationStatus() == null) admin.setIntegrationStatus(new HashMap<>());

        String platform = request.getPlatformName().toUpperCase();

        // 2. Save the Merchant ID
        admin.getPlatformIds().put(platform, request.getMerchantId());

        // 3. Mark as Active
        admin.getIntegrationStatus().put(platform, true);

        adminRepository.save(admin);
    }

    public Map<String, Object> getSubscriptionDashboard(String hotelId) {
        // 1. Get Admin details
        Admin admin = adminRepository.findByHotelId(hotelId)
                .orElseThrow(() -> new RuntimeException("Admin not found"));

        // 2. Fetch available plans
        List<Plan> allPlans = planRepository.findAll();
        Map<String, Object> response = new HashMap<>();

        // Core Dashboard Data
        response.put("currentPlan", admin.getPlanType());
        response.put("availableOptions", allPlans);

        // Adding ONLY the payment document data
        // We extract the 'payment_details' object specifically for the frontend
        org.bson.Document paymentDoc = hotelViewDetailsService.getPaymentInfo();

        if (paymentDoc != null) {
            response.put("paymentDetails", paymentDoc.get("payment_details"));
        }

        return response;
    }

    public Page<CustomerDetails> getCustomersByHotel(String hotelId, int page) {
        // Create Pageable: (page number, page size, sort direction, field name)
        Pageable pageable = PageRequest.of(page, 10, Sort.by(Sort.Direction.DESC, "lastOrderDate"));

        return customerDetailsRepository.findByHotelId(hotelId, pageable);
    }

    @Transactional
    public void logoutAdmin(String refreshToken) {
        adminRefreshTokenRepository.deleteByToken(refreshToken.trim());
    }
}