package xyz.ezsky.anilink.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import xyz.ezsky.anilink.model.dto.UpdateSiteConfigRequest;
import xyz.ezsky.anilink.model.entity.SiteConfig;
import xyz.ezsky.anilink.repository.SiteConfigRepository;
import xyz.ezsky.anilink.service.autofill.AutoFillPreferences;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.lenient;

@ExtendWith(MockitoExtension.class)
class SiteConfigServiceTest {

    @Mock
    private SiteConfigRepository repository;

    private final Map<String, SiteConfig> store = new HashMap<>();
    private SiteConfigService service;

    @BeforeEach
    void setUp() {
        service = new SiteConfigService();
        ReflectionTestUtils.setField(service, "siteConfigRepository", repository);
        when(repository.findByConfigKey(anyString()))
                .thenAnswer(invocation -> Optional.ofNullable(store.get(invocation.getArgument(0))));
        lenient().when(repository.save(any(SiteConfig.class))).thenAnswer(invocation -> {
            SiteConfig config = invocation.getArgument(0);
            if (config.getId() == null) {
                config.setId((long) (store.size() + 1));
            }
            store.put(config.getConfigKey(), config);
            return config;
        });
    }

    @Test
    void autoFillDefaultsMatchAdminContract() {
        AutoFillPreferences prefs = service.getAutoFillPreferences();
        assertThat(prefs.enabled()).isFalse();
        assertThat(prefs.minRole()).isEqualTo("advanced-user");
        assertThat(prefs.minResolution()).isEqualTo(1080);
        assertThat(prefs.subtitleLanguages()).containsExactly("zh-Hans", "zh-Hant");
        assertThat(prefs.subtitleModes()).containsExactly("embedded", "external", "unknown");
        assertThat(prefs.allowMultiSeasonPack()).isFalse();
        assertThat(prefs.checkIntervalMinutes()).isEqualTo(30);
        assertThat(prefs.excludeAiring()).isFalse();
        assertThat(prefs.maxDownloadSizeGb()).isZero();
        assertThat(prefs.allowQualityFallback()).isFalse();
    }

    @Test
    void updatePersistsAutoFillPreferences() {
        UpdateSiteConfigRequest request = new UpdateSiteConfigRequest();
        request.setAutoFillEnabled(true);
        request.setAutoFillMinRole("admin");
        request.setAutoFillLibraryId(123L);
        request.setAutoFillMinResolution(2160);
        request.setAutoFillSubtitleLanguages(List.of("zh-Hant", "zh-Hans", "zh-Hans"));
        request.setAutoFillSubtitleModes(List.of("external"));
        request.setAutoFillPreferredSubgroups(List.of("SweetSub", " LoliHouse "));
        request.setAutoFillExcludedSubgroups(List.of("BadGroup"));
        request.setAutoFillAllowMultiSeasonPack(true);
        request.setAutoFillCheckIntervalMinutes(5);
        request.setAutoFillExcludeAiring(true);
        request.setAutoFillMaxDownloadSizeGb(8.5);
        request.setAutoFillAllowQualityFallback(true);

        service.updateSiteConfig(request);

        AutoFillPreferences prefs = service.getAutoFillPreferences();
        assertThat(prefs.enabled()).isTrue();
        assertThat(prefs.minRole()).isEqualTo("admin");
        assertThat(prefs.libraryId()).isEqualTo(123L);
        assertThat(prefs.minResolution()).isEqualTo(2160);
        assertThat(prefs.subtitleLanguages()).containsExactly("zh-Hant", "zh-Hans");
        assertThat(prefs.subtitleModes()).containsExactly("external");
        assertThat(prefs.preferredSubgroups()).containsExactly("SweetSub", "LoliHouse");
        assertThat(prefs.excludedSubgroups()).containsExactly("BadGroup");
        assertThat(prefs.allowMultiSeasonPack()).isTrue();
        assertThat(prefs.checkIntervalMinutes()).isEqualTo(5);
        assertThat(prefs.excludeAiring()).isTrue();
        assertThat(prefs.maxDownloadSizeGb()).isEqualTo(8.5);
        assertThat(prefs.allowQualityFallback()).isTrue();
    }

    @Test
    void invalidRoleFallsBackToAdvancedUserAndZeroLibraryClearsSelection() {
        UpdateSiteConfigRequest request = new UpdateSiteConfigRequest();
        request.setAutoFillMinRole("not-a-role");
        request.setAutoFillLibraryId(0L);
        request.setAutoFillCheckIntervalMinutes(0);

        service.updateSiteConfig(request);

        AutoFillPreferences prefs = service.getAutoFillPreferences();
        assertThat(prefs.minRole()).isEqualTo("advanced-user");
        assertThat(prefs.libraryId()).isNull();
        assertThat(prefs.checkIntervalMinutes()).isEqualTo(1);
    }
}
