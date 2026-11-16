package com.oxtore.backend.staff.controller;

import com.oxtore.backend.common.error.ApiException;
import com.oxtore.backend.common.security.StoreAccess;
import com.oxtore.backend.upload.ImageUrlResolver;
import com.oxtore.backend.identity.entity.User;
import com.oxtore.backend.identity.repository.IdentityRepository;
import com.oxtore.backend.staff.DTOs.AddEmployeeRequest;
import com.oxtore.backend.staff.DTOs.EmployeeResponse;
import com.oxtore.backend.staff.entity.StoreStaff;
import com.oxtore.backend.staff.enums.StaffRole;
import com.oxtore.backend.staff.mappers.EmployeeMapper;
import com.oxtore.backend.staff.repository.StoreStaffRepository;
import com.oxtore.backend.staff.service.StoreStaffService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** HR of one boutique: only its supervisor and managers may see or change the team. */
@RestController
@RequestMapping("/api/boutiques/{boutiqueId}/employees")
@RequiredArgsConstructor
public class EmployeeAdapterController {

    private final StoreStaffService storeStaffService;
    private final StoreStaffRepository storeStaffRepository;
    private final EmployeeMapper mapper;
    private final IdentityRepository identityRepository;
    private final StoreAccess storeAccess;
    private final ImageUrlResolver imageUrlResolver;

    /** Same alphabet as PublicIdGenerator (no I, L, O, 0, 1). */
    private static final Pattern PUBLIC_ID = Pattern.compile("^[ABCDEFGHJKMNPQRSTUVWXYZ2-9]{8}$");

    @Transactional(readOnly = true)
    @GetMapping
    public ResponseEntity<Map<String, Object>> getAll(@PathVariable("boutiqueId") Long boutiqueId,
                                                      HttpServletRequest http) {
        storeAccess.require(StoreAccess.currentUserId(http), boutiqueId, StoreAccess.MANAGERS);
        List<StoreStaff> staff = storeStaffRepository.findAllByStoreId(boutiqueId); // add if missing: findByStore_Id
        // Load every staff member's user in one query instead of one per row.
        Map<Long, User> users = identityRepository
                .findAllById(staff.stream().map(StoreStaff::getUserId).toList())
                .stream().collect(Collectors.toMap(User::getId, Function.identity()));
        List<EmployeeResponse> data = staff.stream()
                .map(s -> toResponse(s, users.get(s.getUserId())))
                .toList();
        return ResponseEntity.ok(Map.of("data", data, "meta", Map.of()));
    }

    /**
     * Adds an existing user to the team by the public id shown on their profile. Body {userPublicId, role}.
     * 404 USER_NOT_FOUND for an unknown code, 409 ALREADY_MEMBER if they are already in the team.
     */
    @PostMapping
    public ResponseEntity<EmployeeResponse> add(@PathVariable("boutiqueId") Long boutiqueId,
                                                @RequestBody AddEmployeeRequest req, HttpServletRequest http) {
        Long addedBy = StoreAccess.currentUserId(http);
        storeAccess.requireOrPlatformAdmin(addedBy, boutiqueId, StoreAccess.MANAGERS);
        if (req == null) throw ApiException.validation("userPublicId", "userPublicId is required");
        StaffRole role = EmployeeController.parseRole(req.role() == null ? "SELLER" : req.role());
        User user = findByPublicId(req.userPublicId(), "userPublicId");
        if (storeStaffRepository.existsByStoreIdAndUserId(boutiqueId, user.getId())) {
            throw ApiException.conflict("ALREADY_MEMBER", "This person is already in the team").at("userPublicId");
        }
        StoreStaff saved = storeStaffService.addStaff(boutiqueId, user.getId(), role, addedBy);
        return ResponseEntity.status(201).body(toResponse(saved, user));
    }

    /**
     * Finds a user by the public id shown on their profile (e.g. K7PQ2XAM; case, spaces and dashes are ignored).
     * Answers {publicId, fullName, email, phone, avatar} only; 404 USER_NOT_FOUND for an unknown code,
     * 400 VALIDATION_ERROR when the code can't be a public id. Managers of the boutique (or the platform admin).
     */
    @GetMapping("/lookup/{publicId}")
    public ResponseEntity<Map<String, Object>> lookupUser(@PathVariable("boutiqueId") Long boutiqueId,
                                                          @PathVariable("publicId") String publicId,
                                                          HttpServletRequest http) {
        storeAccess.requireOrPlatformAdmin(StoreAccess.currentUserId(http), boutiqueId, StoreAccess.MANAGERS);
        User u = findByPublicId(publicId, "publicId");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("publicId", u.getPublicId());
        body.put("fullName", fullName(u));
        body.put("email", u.getEmail());
        body.put("phone", u.getPhoneNumber());
        body.put("avatar", imageUrlResolver.toPublicUrl(u.getAvatar()));
        return ResponseEntity.ok(body);
    }

    private User findByPublicId(String raw, String field) {
        String code = raw == null ? "" : raw.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
        if (!PUBLIC_ID.matcher(code).matches()) {
            throw ApiException.validation(field, "A user code has 8 letters and digits, e.g. K7PQ2XAM");
        }
        return identityRepository.findByPublicId(code)
                .orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "No user with this code"));
    }

    private static String fullName(User u) {
        return ((u.getFirstName() == null ? "" : u.getFirstName()) + " "
                + (u.getLastName() == null ? "" : u.getLastName())).trim();
    }

    /** The mapper only knows StoreStaff; name/email/phone live on the User, so fill them in here. */
    public EmployeeResponse toResponse(StoreStaff staff, User user) {
        EmployeeResponse base = mapper.toResponse(staff);
        if (user == null) return base;
        return new EmployeeResponse(
                base.id(),
                fullName(user),
                user.getEmail(),
                user.getPhoneNumber(),
                base.avatar(),
                base.role(),
                base.boutiqueId(),
                base.boutiqueName(),
                base.status(),
                base.createdAt());
    }
}
