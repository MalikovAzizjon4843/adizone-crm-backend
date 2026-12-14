package com.crm.controller;

import com.crm.config.Messages;
import com.crm.dto.response.ApiResponse;
import com.crm.entity.enums.UserRole;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Rollar ro'yxati (foydalanuvchilar sahifasidagi tanlov). Nomi — {@code role.<ROL>} xabari joriy tilda
 * ({@code Accept-Language}); kalit topilmasa — o'zbekcha standart nom.
 */
@RestController
@RequestMapping(value = "/api/roles")
@RequiredArgsConstructor
public class RoleController {

    private final Messages messages;

    @GetMapping
    public ResponseEntity<ApiResponse<List<Map<String, String>>>> getRoles() {
        List<Map<String, String>> roles = Arrays.stream(UserRole.values())
            .map(role -> {
                Map<String, String> map = new LinkedHashMap<>();
                map.put("value", role.name());
                map.put("label", messages.getOrDefault("role." + role.name(), defaultLabel(role)));
                return map;
            })
            .collect(Collectors.toList());
        return ResponseEntity.ok(ApiResponse.success(roles));
    }

    private static String defaultLabel(UserRole role) {
        return switch (role) {
            case SUPER_ADMIN -> "Super Admin";
            case ADMIN -> "Admin";
            case SALES_MANAGER -> "Sotuv menejeri";
            case SALES_HEAD -> "Sotuv bo'limi rahbari";
            case TARGETOLOG -> "Targetolog";
            case TEACHER -> "O'qituvchi";
            case ACCOUNTANT -> "Buxgalter";
            case STUDENT -> "O'quvchi";
            case PARENT -> "Ota-ona";
        };
    }
}
