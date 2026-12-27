package xyz.ezsky.anilink.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RoleLevelsTest {

    @Test
    void advancedUserIsBetweenUserAndAdmin() {
        assertThat(RoleLevels.levelOf("user")).isEqualTo(1);
        assertThat(RoleLevels.levelOf("advanced-user")).isEqualTo(2);
        assertThat(RoleLevels.levelOf("admin")).isEqualTo(3);
        assertThat(RoleLevels.levelOf("super-admin")).isEqualTo(4);
    }

    @Test
    void hierarchySatisfiesMinimumRole() {
        assertThat(RoleLevels.hasAtLeast(List.of("user"), "advanced-user")).isFalse();
        assertThat(RoleLevels.hasAtLeast(List.of("advanced-user"), "advanced-user")).isTrue();
        assertThat(RoleLevels.hasAtLeast(List.of("admin"), "advanced-user")).isTrue();
        assertThat(RoleLevels.hasAtLeast(List.of("super-admin"), "advanced-user")).isTrue();
        assertThat(RoleLevels.hasAtLeast(List.of("advanced-user"), "admin")).isFalse();
        assertThat(RoleLevels.hasAtLeast(List.of("super-admin"), "super-admin")).isTrue();
    }

    @Test
    void unknownMinimumRoleFallsBackToExactMatch() {
        assertThat(RoleLevels.hasAtLeast(List.of("custom-role"), "custom-role")).isTrue();
        assertThat(RoleLevels.hasAtLeast(List.of("user"), "custom-role")).isFalse();
    }
}
