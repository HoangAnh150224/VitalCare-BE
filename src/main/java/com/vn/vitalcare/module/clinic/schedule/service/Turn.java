package com.vn.vitalcare.module.clinic.schedule.service;

import java.time.LocalTime;

/** One patient's place in a doctor's day: the Nth turn is where queue number N is expected. */
public record Turn(LocalTime start, LocalTime end) {
}
