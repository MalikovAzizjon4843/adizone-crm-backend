package com.crm.calls;

import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Ochiq APK yuklab olish (autentifikatsiyasiz, {@link CallsSecurityConfig}) — eng so'nggi faol reliz
 * (docs/design/calls.md §7.5). Xodimga havola yuboriladi yoki ilova o'zini yangilaydi; fayl yaxlitligi —
 * {@code GET /api/calls/app/version} dagi {@code sha256} (ETag ham sha256).
 */
@RestController
@RequestMapping(value = "/api/calls/download")
@RequiredArgsConstructor
public class CallDownloadController {

    private final CallReleaseService releaseService;

    @GetMapping(value = "/latest.apk")
    public ResponseEntity<Resource> latest() {
        CallReleaseService.Download d = releaseService.download();
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType(CallReleaseService.APK_MIME))
            .header(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(d.filename()).build().toString())
            .cacheControl(CacheControl.noCache())
            .eTag("\"" + d.sha256() + "\"")
            .body(d.resource());
    }
}
