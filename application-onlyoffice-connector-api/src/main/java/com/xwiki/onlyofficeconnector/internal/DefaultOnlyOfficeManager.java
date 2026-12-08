/*
 * See the NOTICE file distributed with this work for additional
 * information regarding copyright ownership.
 *
 * This is free software; you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as
 * published by the Free Software Foundation; either version 2.1 of
 * the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this software; if not, write to the Free
 * Software Foundation, Inc., 51 Franklin St, Fifth Floor, Boston, MA
 * 02110-1301 USA, or see the FSF site: http://www.fsf.org.
 */
package com.xwiki.onlyofficeconnector.internal;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Provider;
import javax.inject.Singleton;
import javax.servlet.http.HttpServletRequest;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.slf4j.Logger;
import org.xwiki.component.annotation.Component;
import org.xwiki.model.EntityType;
import org.xwiki.model.reference.AttachmentReference;
import org.xwiki.model.reference.AttachmentReferenceResolver;
import org.xwiki.model.reference.EntityReference;
import org.xwiki.security.authorization.AccessDeniedException;
import org.xwiki.security.authorization.ContextualAuthorizationManager;
import org.xwiki.security.authorization.Right;

import com.xpn.xwiki.XWikiContext;
import com.xwiki.onlyofficeconnector.OnlyOfficeManager;
import com.xwiki.onlyofficeconnector.configuration.OnlyOfficeConfiguration;

import io.fusionauth.jwt.Signer;
import io.fusionauth.jwt.Verifier;
import io.fusionauth.jwt.domain.JWT;
import io.fusionauth.jwt.hmac.HMACSigner;
import io.fusionauth.jwt.hmac.HMACVerifier;

/**
 * The default {@link OnlyOfficeManager} implementation that retrieves the JWT secret from the configuration file.
 * <p>
 * Tokens handed to the browser are restricted to an editor configuration for a single attachment the current user
 * may access, and expire. Tokens sent by the Document Server when it downloads a file are only accepted for the
 * exact URL they were issued for.
 *
 * @version $Id$
 * @since 2.2.0
 */
@Component
@Singleton
public class DefaultOnlyOfficeManager implements OnlyOfficeManager
{
    private static final String BEARER_KEY = "Bearer ";

    private static final String DOCUMENT = "document";

    private static final String URL = "url";

    private static final String REST_CONTENT_PATH = "/rest/onlyoffice/attachment/content";

    private static final String ATTACH_REF_PARAM = "attach_ref";

    private static final long EDITOR_TOKEN_VALIDITY_HOURS = 24;

    /**
     * Top level keys allowed in an editor configuration token. Anything else (e.g. {@code url}, {@code payload},
     * {@code c}, {@code key}) would let a user forge tokens for the conversion or command services of the Document
     * Server or for downloads from XWiki.
     */
    private static final Set<String> ALLOWED_EDITOR_KEYS = new HashSet<>(
        Arrays.asList("width", "height", "type", "documentType", DOCUMENT, "editorConfig", "events"));

    @Inject
    private Logger logger;

    @Inject
    private OnlyOfficeConfiguration onlyOfficeConfiguration;

    @Inject
    private ContextualAuthorizationManager authorizationManager;

    @Inject
    private AttachmentReferenceResolver<String> attachmentReferenceResolver;

    @Inject
    @Named("current")
    private AttachmentReferenceResolver<String> currentAttachmentReferenceResolver;

    @Inject
    private Provider<XWikiContext> wikiContextProvider;

    @Override
    public String createToken(final Map<String, Object> payloadClaims)
    {
        try {
            String token = "";
            if (payloadClaims != null && isValidEditorConfig(payloadClaims) && hasRights(payloadClaims)) {
                Signer signer = HMACSigner.newSHA256Signer(onlyOfficeConfiguration.getSecret());
                JWT jwt = new JWT();
                for (Map.Entry<String, Object> entry : payloadClaims.entrySet()) {
                    jwt.addClaim(entry.getKey(), entry.getValue());
                }
                ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC);
                jwt.setIssuedAt(now);
                jwt.setExpiration(now.plusHours(EDITOR_TOKEN_VALIDITY_HOURS));
                token = JWT.getEncoder().encode(jwt, signer);
            }
            return token;
        } catch (Exception e) {
            logger.error("There was an error while attempting to encode the token. Root cause is: [{}]",
                ExceptionUtils.getRootCauseMessage(e));
            return "";
        }
    }

    @Override
    public JWT readToken(final String token)
    {
        try {
            Verifier verifier = HMACVerifier.newVerifier(onlyOfficeConfiguration.getSecret());
            return JWT.getDecoder().decode(token, verifier);
        } catch (Exception exception) {
            logger.warn("Rejected an invalid token. Root cause is: [{}]",
                ExceptionUtils.getRootCauseMessage(exception));
            return null;
        }
    }

    @Override
    public void checkAuthorizationToken() throws SecurityException
    {
        XWikiContext xcontext = this.wikiContextProvider.get();
        HttpServletRequest request = xcontext.getRequest();
        String authHeaderName = onlyOfficeConfiguration.getAuthorizationHeader();
        String authHeader = request.getHeader(authHeaderName);
        if (authHeader == null) {
            throw new SecurityException("Missing authorization header.");
        }
        if (!authHeader.startsWith(BEARER_KEY)) {
            throw new SecurityException("Invalid authorization header format.");
        }

        JWT decoded = readToken(authHeader.substring(BEARER_KEY.length()));
        if (decoded == null) {
            throw new SecurityException("Failed to decode JWT.");
        }
        String tokenUrl = getDownloadUrl(decoded);
        if (tokenUrl == null || !matchesCurrentRequest(tokenUrl, request)) {
            throw new SecurityException("The token was not issued for this request.");
        }
        logger.debug("Authorization token successfully validated.");
    }

    /**
     * The Document Server signs its download requests with a token whose payload holds the URL it downloads.
     */
    @SuppressWarnings("unchecked")
    private String getDownloadUrl(JWT jwt)
    {
        Map<String, Object> claims = jwt.getAllClaims();
        Object payload = claims.get("payload");
        if (payload instanceof Map && ((Map<String, Object>) payload).get(URL) instanceof String) {
            return (String) ((Map<String, Object>) payload).get(URL);
        }
        Object url = claims.get(URL);
        return url instanceof String ? (String) url : null;
    }

    private boolean matchesCurrentRequest(String tokenUrl, HttpServletRequest request)
    {
        try {
            URI uri = new URI(tokenUrl);
            String requestPath = StringUtils.defaultString(request.getServletPath())
                + StringUtils.defaultString(request.getPathInfo());
            return uri.getPath() != null && !requestPath.isEmpty() && uri.getPath().endsWith(requestPath)
                && parseQuery(uri.getRawQuery()).equals(parseQuery(request.getQueryString()));
        } catch (Exception e) {
            return false;
        }
    }

    private Map<String, List<String>> parseQuery(String rawQuery)
    {
        Map<String, List<String>> result = new HashMap<>();
        if (StringUtils.isEmpty(rawQuery)) {
            return result;
        }
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int index = pair.indexOf('=');
            String key = decode(index < 0 ? pair : pair.substring(0, index));
            String value = index < 0 ? "" : decode(pair.substring(index + 1));
            result.computeIfAbsent(key, k -> new ArrayList<>()).add(value);
        }
        return result;
    }

    private String decode(String value)
    {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    private boolean isValidEditorConfig(Map<String, Object> claims)
    {
        for (String key : claims.keySet()) {
            if (!ALLOWED_EDITOR_KEYS.contains(key)) {
                logger.warn("Refusing to sign a token with the claim [{}].", key);
                return false;
            }
        }
        Object document = claims.get(DOCUMENT);
        if (!(document instanceof Map)) {
            return false;
        }
        Map<String, Object> documentMap = (Map<String, Object>) document;
        if (!(documentMap.get("attachRef") instanceof String) || !(documentMap.get(URL) instanceof String)) {
            return false;
        }
        AttachmentReference attachRef = attachmentReferenceResolver.resolve((String) documentMap.get("attachRef"));
        if (!isDownloadUrlFor((String) documentMap.get(URL), attachRef)) {
            logger.warn("Refusing to sign a token whose document URL does not point to [{}].", attachRef);
            return false;
        }
        return true;
    }

    /**
     * Check that the URL the Document Server will download is one of the two XWiki endpoints serving the given
     * attachment, on this XWiki instance.
     */
    private boolean isDownloadUrlFor(String url, AttachmentReference attachRef)
    {
        try {
            HttpServletRequest request = this.wikiContextProvider.get().getRequest();
            String requestUrl = request.getRequestURL().toString();
            String instanceUrl = requestUrl.substring(0, requestUrl.length() - request.getRequestURI().length());
            if (!url.startsWith(instanceUrl + '/')) {
                return false;
            }
            URI uri = new URI(url);
            String path = uri.getPath();
            String contextPath = StringUtils.defaultString(request.getContextPath());
            if (path.equals(contextPath + REST_CONTENT_PATH)) {
                List<String> refs = parseQuery(uri.getRawQuery()).get(ATTACH_REF_PARAM);
                return refs != null && refs.size() == 1
                    && attachRef.equals(currentAttachmentReferenceResolver.resolve(refs.get(0)));
            }
            return path.startsWith(contextPath + getFormatsPath(attachRef));
        } catch (Exception e) {
            return false;
        }
    }

    private String getFormatsPath(AttachmentReference attachRef)
    {
        StringBuilder builder = new StringBuilder("/rest/wikis/");
        builder.append(attachRef.extractReference(EntityType.WIKI).getName());
        List<EntityReference> spaces = attachRef.getDocumentReference().getLastSpaceReference().getReversedReferenceChain();
        for (EntityReference space : spaces) {
            if (space.getType() == EntityType.SPACE) {
                builder.append("/spaces/").append(space.getName());
            }
        }
        builder.append("/pages/").append(attachRef.getDocumentReference().getName());
        builder.append("/attachments/").append(attachRef.getName()).append("/formats/");
        return builder.toString();
    }

    @SuppressWarnings("unchecked")
    private boolean hasRights(Map<String, Object> payloadClaims)
    {
        try {
            Map<String, Object> documentMap = (Map<String, Object>) payloadClaims.get(DOCUMENT);
            AttachmentReference attachRef = attachmentReferenceResolver.resolve((String) documentMap.get("attachRef"));
            authorizationManager.checkAccess(Right.VIEW, attachRef);
            Map<String, Object> permissions = (Map<String, Object>) documentMap.get("permissions");
            if (permissions != null && Boolean.TRUE.equals(permissions.get("edit"))) {
                authorizationManager.checkAccess(Right.EDIT, attachRef);
            }
            return true;
        } catch (AccessDeniedException e) {
            logger.warn("Token creation unauthorized: [{}]", e.getMessage());
        } catch (Exception e) {
            logger.error("There was an error while attempting to check the rights for the token creation. "
                + "Root cause is: [{}]", ExceptionUtils.getRootCauseMessage(e));
        }
        return false;
    }
}
