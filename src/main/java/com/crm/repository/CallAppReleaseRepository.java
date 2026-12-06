package com.crm.repository;

import com.crm.entity.CallAppRelease;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface CallAppReleaseRepository extends JpaRepository<CallAppRelease, Long> {

    List<CallAppRelease> findAllByOrderByVersionCodeDesc();

    /** Eng katta versionCode (faol-nofaolligidan qat'i nazar) — yangi reliz undan katta bo'lishi shart. */
    Optional<CallAppRelease> findFirstByOrderByVersionCodeDesc();

    /** "Eng so'nggi" — faol relizlardan eng katta versionCode. */
    Optional<CallAppRelease> findFirstByActiveTrueOrderByVersionCodeDesc();
}
