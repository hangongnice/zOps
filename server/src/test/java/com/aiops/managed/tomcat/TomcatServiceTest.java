package com.aiops.managed.tomcat;

import static org.junit.jupiter.api.Assertions.*;

import com.aiops.common.BizException;

import org.junit.jupiter.api.Test;

class TomcatServiceTest {
    @Test
    void onlyConfirmedFixedUnitAndActionAccepted() {
        assertDoesNotThrow(
                () ->
                        TomcatService.validate(
                                new TomcatService.Action(
                                        "tomcat9.service", "a".repeat(64), "restart", true)));
        for (var unit :
                new String[] {"opsmind.service", "tomcat.service;reboot", "../../tomcat.service"})
            assertThrows(
                    BizException.class,
                    () ->
                            TomcatService.validate(
                                    new TomcatService.Action(unit, "a".repeat(64), "stop", true)));
        assertThrows(
                BizException.class,
                () ->
                        TomcatService.validate(
                                new TomcatService.Action(
                                        "tomcat.service", "a".repeat(64), "restart", false)));
        assertThrows(
                BizException.class,
                () ->
                        TomcatService.validate(
                                new TomcatService.Action(
                                        "tomcat.service", "a".repeat(64), "kill", true)));
        assertThrows(
                BizException.class,
                () ->
                        TomcatService.validate(
                                new TomcatService.Action("tomcat.service", "old", "start", true)));
    }
}
