package com.crm.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/**
 * "Adizone Qo'ng'iroqlar" Android ilovasi relizi (V94, docs/design/calls.md §7.5). APK fayli diskda
 * ({@code app.calls.apk-dir} + {@link #filePath}); {@link #sha256} — server hisoblagan. Faol relizlardan eng katta
 * {@link #versionCode} — "eng so'nggi" (ilova yangilanishi va ochiq yuklab olish havolasi).
 */
@Entity
@Table(name = "call_app_releases",
    uniqueConstraints = @UniqueConstraint(name = "ux_call_app_releases_version_code", columnNames = "version_code"))
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CallAppRelease {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Android {@code versionCode}; har yangi reliz avvalgi eng kattasidan katta. */
    @Column(name = "version_code", nullable = false)
    private Integer versionCode;

    /** Android {@code versionName} ({@code 1.0.3}). */
    @Column(name = "version_name", nullable = false, length = 50)
    private String versionName;

    /** {@code app.calls.apk-dir} ga nisbatan. */
    @Column(name = "file_path", nullable = false, length = 255)
    private String filePath;

    @Column(name = "sha256", nullable = false, length = 64)
    private String sha256;

    @Column(name = "size_bytes", nullable = false)
    private Long sizeBytes;

    /** Ilova o'z versionCode'i bundan past bo'lsa majburiy yangilanadi. NULL — cheklov yo'q. */
    @Column(name = "min_supported_version_code")
    private Integer minSupportedVersionCode;

    @Column(name = "notes", length = 2000)
    private String notes;

    @Column(name = "is_active", nullable = false)
    private boolean active;

    @Column(name = "uploaded_by")
    private Long uploadedBy;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
