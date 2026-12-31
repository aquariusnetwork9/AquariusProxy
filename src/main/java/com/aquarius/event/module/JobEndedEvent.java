package com.aquarius.event.module;

import com.aquarius.feature.job.JobReport;

public record JobEndedEvent(JobReport report, boolean alreadyTold) { }
