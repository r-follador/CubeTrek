package com.cubetrek.upload.garminconnect;

import com.cubetrek.ExceptionHandling;
import com.cubetrek.database.Users;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.util.UriComponentsBuilder;

@Controller
public class GarminconnectController {
    private static final Logger logger = LoggerFactory.getLogger(GarminconnectController.class);
    private final String callbackUrl;
    private final GarminconnectAuthSession session;
    private final GarminApiClient api;
    private final GarminConnectionService connections;

    public GarminconnectController(@Value("${cubetrek.address}") String address,
                                   GarminconnectAuthSession session, GarminApiClient api, GarminConnectionService connections) {
        this.callbackUrl = address.replaceAll("/+$", "") + "/profile/connectGarmin-step2";
        this.session = session;
        this.api = api;
        this.connections = connections;
    }

    @GetMapping("/profile/connectGarmin-step1")
    public String connectToGarmin(Authentication authentication) {
        Users user = (Users) authentication.getPrincipal();
        try {
            String clientId = api.oauth2ClientId();
            var pending = session.beginOAuth2(user.getId(), callbackUrl);
            logger.info("Garmin authorization started: user={}, auth=OAuth2", user.getId());
            return "redirect:" + UriComponentsBuilder.fromUriString("https://connect.garmin.com/oauth2Confirm")
                    .queryParam("response_type", "code").queryParam("client_id", clientId)
                    .queryParam("state", pending.state()).queryParam("redirect_uri", callbackUrl)
                    .queryParam("code_challenge", pending.challenge()).queryParam("code_challenge_method", "S256")
                    .build().encode().toUriString();
        } catch (Exception e) {
            logger.warn("Garmin authorization could not start: user={}, errorType={}", user.getId(), e.getClass().getSimpleName());
            throw new ExceptionHandling.UnnamedException("Failed", "Cannot connect to Garmin. Please try again.");
        }
    }

    @GetMapping("/profile/connectGarmin-step2")
    public String connectToGarmin2(Authentication authentication,
                                  @RequestParam(required = false) String code,
                                  @RequestParam(required = false) String state,
                                  @RequestParam(required = false) String error) {
        Users user = (Users) authentication.getPrincipal();
        try {
            var pending = session.consumeOAuth2(user.getId(), state);
            if (error != null || code == null || code.isBlank()) {
                throw new IllegalArgumentException("Garmin consent was declined");
            }
            GarminTokens tokens = api.exchangeCode(code, pending.verifier(), pending.redirectUri());
            String userId = api.userId(tokens.accessToken());
            boolean allowed = api.activityExportAllowed(tokens.accessToken());
            connections.linkOAuth2(user, userId, tokens, allowed);
            logger.info("Garmin account linked: user={}, auth=OAuth2", user.getId());
            return "redirect:/profile";
        } catch (ExceptionHandling.UnnamedException e) {
            throw e;
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            logger.warn("Garmin account link failed: user={}, errorType={}", user.getId(), e.getClass().getSimpleName());
            throw new ExceptionHandling.UnnamedException("Failed", "Cannot link Garmin account. Please start the connection again.");
        }
    }
}
