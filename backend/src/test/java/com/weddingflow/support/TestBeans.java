package com.weddingflow.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import com.weddingflow.invitation.RsvpQueries;
import com.weddingflow.seating.internal.ai.FakeSeatingAdvisor;
import com.weddingflow.seating.internal.app.ScriptedAttendance;

/** Test-only beans shared by every integration test context. */
@TestConfiguration(proxyBeanMethods = false)
public class TestBeans {

    @Bean
    @Primary
    MutableClock mutableClock() {
        return new MutableClock();
    }

    /** Scripted RSVP answers for seating tests over the stored ones (see the class). */
    @Bean
    @Primary
    ScriptedAttendance scriptedAttendance(RsvpQueries rsvp) {
        return new ScriptedAttendance(rsvp);
    }

    /** The AI seating advisor: never the Claude API in tests (D-101). */
    @Bean
    @Primary
    FakeSeatingAdvisor fakeSeatingAdvisor() {
        return new FakeSeatingAdvisor();
    }
}
