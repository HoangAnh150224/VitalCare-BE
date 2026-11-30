package com.vn.vitalcare.module.iomt.vitals.repo;

import com.vn.vitalcare.domain.iomt.vitals.MeasurementSession;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MeasurementSessionRepository extends JpaRepository<MeasurementSession, Long> {

    Optional<MeasurementSession> findByDeviceIdAndClientSessionId(Long deviceId, String clientSessionId);
}
