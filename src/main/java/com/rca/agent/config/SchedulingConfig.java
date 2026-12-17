package com.rca.agent.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Turns on {@code @Scheduled} jobs, such as deleting analyses past their maximum age. */
@Configuration
@EnableScheduling
public class SchedulingConfig {}
