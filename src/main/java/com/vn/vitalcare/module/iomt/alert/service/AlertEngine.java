package com.vn.vitalcare.module.iomt.alert.service;

import com.vn.vitalcare.module.iomt.alert.repo.AlertActionRepository;
import com.vn.vitalcare.module.iomt.alert.repo.AlertRepository;
import com.vn.vitalcare.module.iomt.alert.repo.AlertRuleRepository;

import com.vn.vitalcare.module.iomt.vitals.service.DeviceUpload;
import com.vn.vitalcare.module.iomt.vitals.service.VitalEvents;
import com.vn.vitalcare.module.iomt.vitals.repo.VitalSignsRepository;
import com.vn.vitalcare.domain.iomt.alert.Alert;
import com.vn.vitalcare.domain.iomt.alert.AlertAction;
import com.vn.vitalcare.domain.iomt.alert.AlertRule;
import com.vn.vitalcare.domain.iomt.vitals.VitalSigns;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Checks each stored reading against the rules (BF-05 Alert Rule Evaluation).
 *
 * <p>After the reading is committed and in a transaction of its own: a fault
 * here can delay an alert, never lose a reading. Per measure, a patient's own
 * rules for a direction (below / above) replace the clinic's for that direction
 * (BR-21); of the rules broken, the most severe one speaks. An alert already
 * open for that patient and measure takes the reading in instead of a second
 * alert being raised.
 *
 * <p>A device carries thresholds of its own and may flag a reading itself. Its
 * verdict stands beside the rules, so an alarm is raised with every rule
 * switched off, and the more severe of the two speaks.
 */
@Component
public class AlertEngine {

    private static final Logger log = LoggerFactory.getLogger(AlertEngine.class);

    static final Map<String, String> LABELS = Map.of(
            "HEART_RATE", "Nhịp tim", "SPO2", "SpO₂", "SKIN_TEMPERATURE", "Nhiệt độ da",
            "BODY_TEMPERATURE", "Nhiệt độ cơ thể");
    static final Map<String, String> UNITS = Map.of("HEART_RATE", " bpm", "SPO2", "%", "SKIN_TEMPERATURE", " °C",
            "BODY_TEMPERATURE", " °C");

    private final VitalSignsRepository vitals;
    private final AlertRuleRepository rules;
    private final AlertRepository alerts;
    private final AlertActionRepository actions;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    public AlertEngine(VitalSignsRepository vitals, AlertRuleRepository rules, AlertRepository alerts,
                       AlertActionRepository actions, ApplicationEventPublisher events, Clock clock) {
        this.vitals = vitals;
        this.rules = rules;
        this.alerts = alerts;
        this.actions = actions;
        this.events = events;
        this.clock = clock;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void on(VitalEvents.Recorded recorded) {
        try {
            vitals.findWithDetailsById(recorded.vitalId())
                    .ifPresent(reading -> evaluate(reading, recorded.deviceAlerts()));
        } catch (RuntimeException e) {
            log.error("Alert rules could not be checked for reading {}", recorded.vitalId(), e);
            throw e;
        }
    }

    /** Evaluates one reading by the rules alone; package-visible for tests. */
    void evaluate(VitalSigns reading) {
        evaluate(reading, List.of());
    }

    /** Evaluates one reading by the rules and by what the device flagged in it. */
    void evaluate(VitalSigns reading, List<DeviceUpload.DeviceAlert> deviceAlerts) {
        if (!reading.isValid() || reading.getCustomer() == null) {
            return;
        }
        UUID clinicId = reading.getDevice() == null ? null : reading.getDevice().getClinicId();
        Long customerId = reading.getCustomer().getId();
        alerts.lockPatient(customerId);
        List<AlertRule> applicable = applicable(rules.findApplicable(customerId, clinicId));
        for (String metric : List.of("HEART_RATE", "SPO2", "SKIN_TEMPERATURE", "BODY_TEMPERATURE")) {
            BigDecimal value = valueOf(reading, metric);
            if (value == null) {
                continue;
            }
            // Rules first: at equal severity the rule speaks, it has a name and a threshold on record.
            Stream.concat(
                            applicable.stream().filter(r -> metric.equals(r.getMetric()) && r.breachedBy(value)),
                            deviceAlerts.stream().map(a -> deviceVerdict(a, clinicId))
                                    .filter(r -> r != null && metric.equals(r.getMetric())))
                    .max(Comparator.comparingInt((AlertRule r) -> Alert.rank(r.getSeverity())))
                    .ifPresent(rule -> raise(reading, rule, value));
        }
    }

    /**
     * The verdict of the device as a rule that is never saved, so it runs through the same path as one;
     * null for a verdict that names no known measure or severity.
     */
    static AlertRule deviceVerdict(DeviceUpload.DeviceAlert alert, UUID clinicId) {
        if (alert == null || alert.metric() == null || alert.severity() == null) {
            return null;
        }
        String metric = alert.metric().trim().toUpperCase(Locale.ROOT);
        String severity = alert.severity().trim().toUpperCase(Locale.ROOT);
        if (!LABELS.containsKey(metric) || Alert.rank(severity) == 0) {
            return null;
        }
        String operator = alert.operator() == null ? "" : alert.operator().trim().toUpperCase(Locale.ROOT);
        boolean worded = alert.threshold() != null
                && (AlertRule.BELOW.equals(operator) || AlertRule.ABOVE.equals(operator));
        return AlertRule.ofDevice(clinicId, metric, severity, worded ? operator : null,
                worded ? alert.threshold() : null);
    }

    /**
     * The rules a reading of this patient is held against, for the patient's own phone: it keeps every
     * stored record that breaks one as it is instead of averaging it into its cycle.
     */
    @Transactional(readOnly = true)
    public List<AlertRule> rulesFor(Long customerId, UUID clinicId) {
        return applicable(rules.findApplicable(customerId, clinicId));
    }

    /** BR-21: for a measure and direction, the patient's own rules, if there are any, else the clinic's. */
    static List<AlertRule> applicable(List<AlertRule> all) {
        Set<String> ownKeys = all.stream().filter(AlertRule::isPatientRule)
                .map(r -> r.getMetric() + "/" + r.getOperator()).collect(Collectors.toSet());
        return all.stream()
                .filter(r -> r.isPatientRule() || !ownKeys.contains(r.getMetric() + "/" + r.getOperator()))
                .toList();
    }

    private void raise(VitalSigns reading, AlertRule rule, BigDecimal value) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        String message = message(rule, value);
        Optional<Alert> open = alerts.findActive(reading.getCustomer().getId(), rule.getMetric()).stream().findFirst();
        if (open.isPresent()) {
            Alert alert = open.get();
            boolean worse = alert.repeat(rule, value, message, now);
            actions.save(new AlertAction(alert, worse ? AlertAction.SEVERITY_RAISED : AlertAction.REPEATED, now)
                    .reading(reading, value));
            if (worse) {
                events.publishEvent(new AlertEvents.Raised(alert.getId(), alert.getClinicId(),
                        reading.getCustomer().getId(), alert.getSeverity(), false));
            }
            return;
        }
        Alert alert = new Alert();
        alert.raise(reading, rule, value, message, now);
        Alert saved = alerts.persist(alert);
        actions.save(new AlertAction(saved, AlertAction.TRIGGERED, now).reading(reading, value));
        events.publishEvent(new AlertEvents.Raised(saved.getId(), saved.getClinicId(), reading.getCustomer().getId(),
                saved.getSeverity(), true));
    }

    static String message(AlertRule rule, BigDecimal value) {
        String unit = UNITS.get(rule.getMetric());
        if (rule.getThreshold() == null) {
            return "%s %s%s bất thường (%s)".formatted(LABELS.get(rule.getMetric()), plain(value), unit,
                    rule.getName());
        }
        return "%s %s%s %s ngưỡng %s%s (%s)".formatted(LABELS.get(rule.getMetric()), plain(value), unit,
                AlertRule.BELOW.equals(rule.getOperator()) ? "dưới" : "vượt", plain(rule.getThreshold()), unit,
                rule.getName());
    }

    private static String plain(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }

    static BigDecimal valueOf(VitalSigns v, String metric) {
        return switch (metric) {
            case "HEART_RATE" -> v.getHeartRate() == null ? null : BigDecimal.valueOf(v.getHeartRate());
            case "SPO2" -> v.getSpo2();
            case "SKIN_TEMPERATURE" -> v.getTemperature();
            case "BODY_TEMPERATURE" -> v.getBodyTemperature();
            default -> null;
        };
    }

}
