package com.weddingflow.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.weddingflow.seating.internal.app.ScriptedAttendance;

/** Test-only beans shared by every integration test context. */
@TestConfiguration(proxyBeanMethods = false)
public class TestBeans {

    @Bean
    @Primary
    MutableClock mutableClock() {
        return new MutableClock();
    }

    /** Scripted RSVP answers for seating until invitation exposes RsvpQueries (see the class). */
    @Bean
    @Primary
    ScriptedAttendance scriptedAttendance(JdbcClient jdbc) {
        return new ScriptedAttendance(jdbc);
    }
}
