package com.cubetrek.upload.garminconnect;

import com.cubetrek.ExceptionHandling;
import com.cubetrek.database.UserThirdpartyConnect;
import com.cubetrek.database.UserThirdpartyConnectRepository;
import com.cubetrek.database.Users;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.security.core.Authentication;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GarminAuthorizationTest {
    private final GarminconnectAuthSession session = new GarminconnectAuthSession();
    private final GarminApiClient api = mock(GarminApiClient.class);
    private final GarminConnectionService connections = mock(GarminConnectionService.class);
    private final GarminconnectController controller = new GarminconnectController(
            "https://cubetrek.test/", session, api, connections);
    private final Users user = new Users();
    private final Authentication auth = mock(Authentication.class);
    private final GarminTokens tokens = new GarminTokens("access", "refresh",
            Instant.now().plusSeconds(3600), Instant.now().plusSeconds(90 * 86400));

    @BeforeEach
    void authenticate() {
        ReflectionTestUtils.setField(user, "id", 42L);
        when(auth.getPrincipal()).thenReturn(user);
    }

    @ParameterizedTest
    @ValueSource(longs = {2, 42, 697, 4007})
    void everyUserStartsOauth2WithPkceAndRandomState(long userId) throws Exception {
        ReflectionTestUtils.setField(user, "id", userId);
        when(api.oauth2ClientId()).thenReturn("client");

        String redirect = controller.connectToGarmin(auth);

        var pending = (GarminconnectAuthSession.Pending) ReflectionTestUtils.getField(session, "pending");
        assertNotNull(pending);
        assertEquals(userId, pending.userId());
        assertEquals("https://cubetrek.test/profile/connectGarmin-step2", pending.redirectUri());
        assertEquals(43, pending.verifier().length());
        assertEquals(43, pending.state().length());
        assertNotEquals(pending.state(), pending.verifier());
        assertTrue(redirect.startsWith("redirect:https://connect.garmin.com/oauth2Confirm?"));
        assertTrue(redirect.contains("client_id=client"));
        assertTrue(redirect.contains("code_challenge_method=S256"));
        assertTrue(redirect.contains("code_challenge=" + pending.challenge()));
        assertTrue(redirect.contains("state=" + pending.state()));
        assertFalse(redirect.contains(pending.verifier()));
        verifyNoInteractions(connections);
    }

    @Test
    void missingClientCredentialsFailWithoutStartingAuthorization() throws Exception {
        when(api.oauth2ClientId()).thenThrow(new IOException("Not configured"));

        assertThrows(ExceptionHandling.UnnamedException.class, () -> controller.connectToGarmin(auth));

        assertNull(ReflectionTestUtils.getField(session, "pending"));
        verify(api).oauth2ClientId();
        verifyNoMoreInteractions(api);
        verifyNoInteractions(connections);
    }

    @Test
    void callbackFetchesIdentityAndPermissionsBeforeSavingConnection() throws Exception {
        when(api.oauth2ClientId()).thenReturn("client");
        controller.connectToGarmin(auth);
        var pending = (GarminconnectAuthSession.Pending) ReflectionTestUtils.getField(session, "pending");
        assertNotNull(pending);
        when(api.exchangeCode("code", pending.verifier(), pending.redirectUri())).thenReturn(tokens);
        when(api.userId("access")).thenReturn("stable-id");
        when(api.activityExportAllowed("access")).thenReturn(true);

        assertEquals("redirect:/profile", controller.connectToGarmin2(auth, "code", pending.state(), null));

        var order = inOrder(api, connections);
        order.verify(api).exchangeCode("code", pending.verifier(), pending.redirectUri());
        order.verify(api).userId("access");
        order.verify(api).activityExportAllowed("access");
        order.verify(connections).linkOAuth2(user, "stable-id", tokens, true);
        assertThrows(ExceptionHandling.UnnamedException.class,
                () -> controller.connectToGarmin2(auth, "code", pending.state(), null));
        verify(api, times(1)).exchangeCode(anyString(), anyString(), anyString());
        verify(connections, times(1)).linkOAuth2(any(), anyString(), any(), anyBoolean());
    }

    @Test
    void sessionCannotBeUsedByAnotherAuthenticatedUser() {
        var pending = session.beginOAuth2(42L, "https://cubetrek.test/callback");
        var otherUser = new Users();
        ReflectionTestUtils.setField(otherUser, "id", 43L);
        when(auth.getPrincipal()).thenReturn(otherUser);

        assertThrows(ExceptionHandling.UnnamedException.class,
                () -> controller.connectToGarmin2(auth, "code", pending.state(), null));
        verifyNoInteractions(api, connections);
    }

    @Test
    void declinedConsentDoesNotExchangeTokensOrSaveConnection() {
        var pending = session.beginOAuth2(42L, "https://cubetrek.test/callback");

        assertThrows(ExceptionHandling.UnnamedException.class,
                () -> controller.connectToGarmin2(auth, null, pending.state(), "access_denied"));
        assertNull(ReflectionTestUtils.getField(session, "pending"));
        verifyNoInteractions(api, connections);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" "})
    void missingCodeDoesNotExchangeTokens(String code) {
        var pending = session.beginOAuth2(42L, "https://cubetrek.test/callback");

        assertThrows(ExceptionHandling.UnnamedException.class,
                () -> controller.connectToGarmin2(auth, code, pending.state(), null));
        verifyNoInteractions(api, connections);
    }

    @Test
    void controllerWiresWithoutRolloutConfiguration() {
        new ApplicationContextRunner()
                .withBean(GarminconnectController.class)
                .withBean(GarminconnectAuthSession.class, () -> session)
                .withBean(GarminApiClient.class, () -> api)
                .withBean(GarminConnectionService.class, () -> connections)
                .withPropertyValues("cubetrek.address=https://cubetrek.test/")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertEquals("https://cubetrek.test/profile/connectGarmin-step2",
                            ReflectionTestUtils.getField(context.getBean(GarminconnectController.class), "callbackUrl"));
                });
    }

    @Test
    void callbackHonorsDeniedActivityPermission() throws Exception {
        var pending = session.beginOAuth2(42L, "https://cubetrek.test/profile/connectGarmin-step2");
        when(api.exchangeCode("code", pending.verifier(), pending.redirectUri())).thenReturn(tokens);
        when(api.userId("access")).thenReturn("stable-id");
        when(api.activityExportAllowed("access")).thenReturn(false);

        assertEquals("redirect:/profile", controller.connectToGarmin2(auth, "code", pending.state(), null));
        verify(connections).linkOAuth2(user, "stable-id", tokens, false);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"wrong"})
    void rejectsInvalidStateBeforeAnyApiCall(String state) {
        session.beginOAuth2(42L, "https://cubetrek.test/callback");

        assertThrows(ExceptionHandling.UnnamedException.class,
                () -> controller.connectToGarmin2(auth, "code", state, null));
        verifyNoInteractions(api, connections);
    }

    @Test
    void callbackWithoutAuthorizationSessionDoesNotExchangeTokens() {
        assertThrows(ExceptionHandling.UnnamedException.class,
                () -> controller.connectToGarmin2(auth, "code", "state", null));
        verifyNoInteractions(api, connections);
    }

    @Test
    void sessionRejectsOtherUserAndExpiredAuthorization() {
        var pending = session.beginOAuth2(42L, "https://cubetrek.test/callback");
        assertThrows(IllegalArgumentException.class, () -> session.consumeOAuth2(43L, pending.state()));
        ReflectionTestUtils.setField(session, "pending", new GarminconnectAuthSession.Pending(42L,
                Instant.now().minusSeconds(601), "state", "verifier", "callback"));
        assertThrows(IllegalArgumentException.class, () -> session.consumeOAuth2(42L, "state"));
    }

    @Test
    void pkceMatchesRfc7636Vector() {
        var pending = new GarminconnectAuthSession.Pending(42L, Instant.now(), "state",
                "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk", "callback");
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", pending.challenge());
    }

    @Test
    void newConnectionSavesIdentityAndOauth2Credentials() {
        var repository = mock(UserThirdpartyConnectRepository.class);

        new GarminConnectionService(repository).linkOAuth2(user, "stable-id", tokens, true);

        var saved = ArgumentCaptor.forClass(UserThirdpartyConnect.class);
        verify(repository).saveAndFlush(saved.capture());
        var connection = saved.getValue();
        assertSame(user, connection.getUser());
        assertEquals("stable-id", connection.getGarminUserid());
        assertEquals("access", connection.getGarminOauth2AccessToken());
        assertEquals("refresh", connection.getGarminOauth2RefreshToken());
        assertEquals(tokens.accessExpiresAt(), connection.getGarminOauth2AccessTokenExpiresAt());
        assertEquals(tokens.refreshExpiresAt(), connection.getGarminOauth2RefreshTokenExpiresAt());
        assertTrue(connection.isGarminEnabled());
        assertNull(connection.getGarminUseraccesstoken());
        assertNull(connection.getGarminUseraccesstokenSecret());
        assertNull(connection.getGarminOauth2MigrationCompletedAt());
    }

    @Test
    void relinkClearsLegacyCredentialsAndMigrationStateWithoutChangingOtherProviders() {
        var repository = mock(UserThirdpartyConnectRepository.class);
        var existing = new UserThirdpartyConnect();
        existing.setId(7L);
        existing.setGarminUserid("old-id");
        existing.setGarminUseraccesstoken("legacy-token");
        existing.setGarminUseraccesstokenSecret("legacy-secret");
        existing.setGarminOauth2AccessToken("old-access");
        existing.setGarminOauth2RefreshToken("old-refresh");
        existing.setGarminOauth2ExchangeStartedAt(Instant.now());
        existing.setGarminOauth2MigrationCompletedAt(Instant.now());
        existing.setGarminOauth2ReconnectRequired(true);
        existing.setGarminEnabled(true);
        existing.setPolarUseraccesstoken("polar-token");
        when(repository.lockByUserId(42L)).thenReturn(existing);

        new GarminConnectionService(repository).linkOAuth2(user, "new-id", tokens, false);

        assertEquals("new-id", existing.getGarminUserid());
        assertNull(existing.getGarminUseraccesstoken());
        assertNull(existing.getGarminUseraccesstokenSecret());
        assertEquals("access", existing.getGarminOauth2AccessToken());
        assertEquals("refresh", existing.getGarminOauth2RefreshToken());
        assertEquals(tokens.accessExpiresAt(), existing.getGarminOauth2AccessTokenExpiresAt());
        assertEquals(tokens.refreshExpiresAt(), existing.getGarminOauth2RefreshTokenExpiresAt());
        assertNull(existing.getGarminOauth2ExchangeStartedAt());
        assertNull(existing.getGarminOauth2MigrationCompletedAt());
        assertFalse(existing.isGarminOauth2ReconnectRequired());
        assertFalse(existing.isGarminEnabled());
        assertEquals("polar-token", existing.getPolarUseraccesstoken());
        verify(repository).saveAndFlush(existing);
    }

    @Test
    void linkingRefusesIdentityOwnedByAnotherCubetrekUser() {
        var repository = mock(UserThirdpartyConnectRepository.class);
        var other = new UserThirdpartyConnect();
        other.setId(8L);
        when(repository.findByGarminUserid("taken")).thenReturn(other);

        assertThrows(ExceptionHandling.UnnamedException.class,
                () -> new GarminConnectionService(repository).linkOAuth2(user, "taken", tokens, true));
        verify(repository, never()).saveAndFlush(any());
    }
}
