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
package de.darksoon.officecollab.internal;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Provider;
import javax.inject.Singleton;
import javax.servlet.http.HttpServletRequest;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.slf4j.Logger;
import org.xwiki.component.annotation.Component;
import org.xwiki.configuration.ConfigurationSource;
import org.xwiki.model.EntityType;
import org.xwiki.model.reference.AttachmentReference;
import org.xwiki.model.reference.AttachmentReferenceResolver;
import org.xwiki.model.reference.DocumentReference;
import org.xwiki.model.reference.EntityReference;
import org.xwiki.model.reference.EntityReferenceSerializer;
import org.xwiki.netflux.EntityChannel;
import org.xwiki.netflux.EntityChannelStore;
import org.xwiki.security.authorization.ContextualAuthorizationManager;
import org.xwiki.security.authorization.Right;

import com.xpn.xwiki.XWikiContext;
import com.xpn.xwiki.doc.XWikiAttachment;
import com.xpn.xwiki.doc.XWikiDocument;

import de.darksoon.officecollab.OnlyOfficeManager;
import de.darksoon.officecollab.configuration.OnlyOfficeConfiguration;
import io.fusionauth.jwt.Signer;
import io.fusionauth.jwt.Verifier;
import io.fusionauth.jwt.domain.JWT;
import io.fusionauth.jwt.hmac.HMACSigner;
import io.fusionauth.jwt.hmac.HMACVerifier;

/**
 * Default {@link OnlyOfficeManager}.
 * <p>
 * The browser only tells which attachment it wants to open. Everything security relevant in the editor token (the
 * URL the Document Server downloads, the permissions, the user and the co-editing key) is computed here. Tokens sent
 * by the Document Server when it downloads a file are only accepted for the exact URL they were issued for.
 *
 * @version $Id$
 * @since 1.0.0
 */
@Component
@Singleton
public class DefaultOnlyOfficeManager implements OnlyOfficeManager
{
    private static final String BEARER_KEY = "Bearer ";

    private static final String DOCUMENT = "document";

    private static final String EDITOR_CONFIG = "editorConfig";

    private static final String URL = "url";

    private static final String KEY = "key";

    private static final String EDIT = "edit";

    private static final String CONTENT_PATH = "/rest/officecollab/attachment/content";

    private static final String FORMATS_SEGMENT = "/officecollab-formats/";

    private static final Pattern FORMATS_URL = Pattern.compile("/officecollab-formats/([a-z0-9]{1,8})(?:[?#].*)?$");

    private static final Pattern SAFE_TOKEN = Pattern.compile("[A-Za-z0-9_.\\-]{1,128}");

    private static final Pattern LANG = Pattern.compile("[A-Za-z]{2,3}(?:[-_][A-Za-z0-9]{2,8})?");

    private static final List<String> DOCUMENT_TYPES =
        Arrays.asList("word", "cell", "slide", "pdf", "text", "spreadsheet", "presentation");

    private static final List<String> EDITOR_TYPES = Arrays.asList("desktop", "mobile", "embedded");

    private static final long EDITOR_TOKEN_VALIDITY_HOURS = 24;

    @Inject
    private Logger logger;

    @Inject
    private OnlyOfficeConfiguration onlyOfficeConfiguration;

    @Inject
    private ContextualAuthorizationManager authorizationManager;

    @Inject
    private AttachmentReferenceResolver<String> attachmentReferenceResolver;

    @Inject
    private EntityReferenceSerializer<String> serializer;

    @Inject
    private Provider<EntityChannelStore> channelStoreProvider;

    @Inject
    @Named("xwikicfg")
    private ConfigurationSource xwikiCfg;

    @Inject
    private Provider<XWikiContext> wikiContextProvider;

    @Override
    @SuppressWarnings("unchecked")
    public String createToken(final Map<String, Object> clientConfig)
    {
        try {
            if (clientConfig == null || !(clientConfig.get(DOCUMENT) instanceof Map)) {
                return "";
            }
            Map<String, Object> clientDocument = (Map<String, Object>) clientConfig.get(DOCUMENT);
            if (!(clientDocument.get("attachRef") instanceof String)) {
                return "";
            }
            AttachmentReference attachRef =
                this.attachmentReferenceResolver.resolve((String) clientDocument.get("attachRef"));
            if (!this.authorizationManager.hasAccess(Right.VIEW, attachRef)) {
                this.logger.warn("Token creation refused: no view right on [{}].", attachRef);
                return "";
            }
            boolean canEdit = !this.onlyOfficeConfiguration.isViewOnly()
                && this.authorizationManager.hasAccess(Right.EDIT, attachRef)
                && isEditRequested(clientDocument);

            Map<String, Object> claims = buildEditorConfig(clientConfig, clientDocument, attachRef, canEdit);
            Signer signer = HMACSigner.newSHA256Signer(this.onlyOfficeConfiguration.getSecret());
            JWT jwt = new JWT();
            claims.forEach(jwt::addClaim);
            ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC);
            jwt.setIssuedAt(now);
            jwt.setExpiration(now.plusHours(EDITOR_TOKEN_VALIDITY_HOURS));
            return JWT.getEncoder().encode(jwt, signer);
        } catch (Exception e) {
            this.logger.error("Failed to create the editor token. Root cause is: [{}]",
                ExceptionUtils.getRootCauseMessage(e));
            return "";
        }
    }

    @SuppressWarnings("unchecked")
    private boolean isEditRequested(Map<String, Object> clientDocument)
    {
        Object permissions = clientDocument.get("permissions");
        return permissions instanceof Map && Boolean.TRUE.equals(((Map<String, Object>) permissions).get(EDIT));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> buildEditorConfig(Map<String, Object> clientConfig,
        Map<String, Object> clientDocument, AttachmentReference attachRef, boolean canEdit)
    {
        Map<String, Object> config = new LinkedHashMap<>();
        copyIfAllowed(clientConfig, "type", config, EDITOR_TYPES);
        copyIfAllowed(clientConfig, "documentType", config, DOCUMENT_TYPES);

        Map<String, Object> document = new LinkedHashMap<>();
        document.put("title", attachRef.getName());
        document.put(URL, getDownloadUrl(attachRef, clientDocument.get(URL)));
        document.put("attachRef", this.serializer.serialize(attachRef));
        String fileType = StringUtils.substringAfterLast(attachRef.getName(), ".").toLowerCase();
        if (SAFE_TOKEN.matcher(fileType).matches()) {
            document.put("fileType", fileType);
        }
        String key = getDocumentKey(attachRef, clientDocument.get(KEY));
        document.put(KEY, key);
        document.put("vkey", key);
        Map<String, Object> permissions = new LinkedHashMap<>();
        permissions.put(EDIT, canEdit);
        permissions.put("review", canEdit);
        permissions.put("comment", canEdit);
        permissions.put("fillForms", canEdit);
        permissions.put("modifyFilter", canEdit);
        permissions.put("modifyContentControl", canEdit);
        permissions.put("download", true);
        permissions.put("print", true);
        document.put("permissions", permissions);
        config.put(DOCUMENT, document);

        Map<String, Object> editorConfig = new LinkedHashMap<>();
        editorConfig.put("mode", canEdit ? EDIT : "view");
        Object clientEditorConfig = clientConfig.get(EDITOR_CONFIG);
        if (clientEditorConfig instanceof Map) {
            Object lang = ((Map<String, Object>) clientEditorConfig).get("lang");
            if (lang instanceof String && LANG.matcher((String) lang).matches()) {
                editorConfig.put("lang", lang);
            }
        }
        XWikiContext xcontext = this.wikiContextProvider.get();
        DocumentReference userReference = xcontext.getUserReference();
        Map<String, Object> user = new LinkedHashMap<>();
        String userId = userReference != null ? this.serializer.serialize(userReference) : "XWikiGuest";
        user.put("id", userId);
        user.put("name", userReference != null ? xcontext.getWiki().getPlainUserName(userReference, xcontext)
            : "Guest");
        editorConfig.put("user", user);
        config.put(EDITOR_CONFIG, editorConfig);
        return config;
    }

    private void copyIfAllowed(Map<String, Object> source, String key, Map<String, Object> target,
        List<String> allowed)
    {
        Object value = source.get(key);
        if (value instanceof String && allowed.contains(value)) {
            target.put(key, value);
        }
    }

    /**
     * The URL is always computed from the attachment reference. The client may only choose between the plain content
     * endpoint and the conversion endpoint of the same attachment.
     */
    private String getDownloadUrl(AttachmentReference attachRef, Object clientUrl)
    {
        String base = getBaseUrl();
        if (clientUrl instanceof String) {
            Matcher matcher = FORMATS_URL.matcher((String) clientUrl);
            if (matcher.find()) {
                return base + getFormatsPath(attachRef) + matcher.group(1) + "?fallback=true";
            }
        }
        return base + CONTENT_PATH + "?attach_ref=" + encodeQuery(this.serializer.serialize(attachRef));
    }

    /**
     * Only the key of the co-editing channel of this very attachment may be reused; anything else would let a user
     * join the editing session of another document. Otherwise a fresh random key is used.
     * <p>
     * The Document Server caches a document under its key, so the attachment version is part of the key: everybody
     * who opens the same version edits together, and a saved version is never served from the cache of the previous
     * one.
     */
    private String getDocumentKey(AttachmentReference attachRef, Object clientKey)
    {
        if (clientKey instanceof String && SAFE_TOKEN.matcher((String) clientKey).matches()) {
            try {
                Optional<EntityChannel> channel = this.channelStoreProvider.get()
                    .getChannel(attachRef.getDocumentReference(), Arrays.asList(attachRef.getName(), "xoo"));
                if (channel.isPresent() && clientKey.equals(channel.get().getKey())) {
                    return clientKey + getVersionSuffix(attachRef);
                }
            } catch (Exception e) {
                this.logger.debug("Could not look up the co-editing channel: [{}]",
                    ExceptionUtils.getRootCauseMessage(e));
            }
        }
        return UUID.randomUUID().toString().replace("-", "").substring(0, 20);
    }

    private String getVersionSuffix(AttachmentReference attachRef)
    {
        try {
            XWikiContext xcontext = this.wikiContextProvider.get();
            XWikiDocument document = xcontext.getWiki().getDocument(attachRef.getDocumentReference(), xcontext);
            XWikiAttachment attachment = document.getAttachment(attachRef.getName());
            if (attachment != null) {
                String version = attachment.getVersion().replaceAll("[^A-Za-z0-9]", "-");
                if (SAFE_TOKEN.matcher(version).matches()) {
                    return "_v" + version;
                }
            }
        } catch (Exception e) {
            this.logger.debug("Could not read the attachment version: [{}]", ExceptionUtils.getRootCauseMessage(e));
        }
        // Unknown version: never reuse a cached document.
        return "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    /**
     * @return the base URL under which the Document Server reaches XWiki, including the context path, without
     *     trailing slash
     */
    String getBaseUrl()
    {
        String configured = this.onlyOfficeConfiguration.getXWikiUrl();
        if (StringUtils.isBlank(configured)) {
            configured = this.xwikiCfg.getProperty("xwiki.home", "");
        }
        if (StringUtils.isNotBlank(configured)) {
            return StringUtils.removeEnd(configured.trim(), "/");
        }
        HttpServletRequest request = this.wikiContextProvider.get().getRequest();
        String requestUrl = request.getRequestURL().toString();
        return requestUrl.substring(0, requestUrl.length() - request.getRequestURI().length())
            + StringUtils.defaultString(request.getContextPath());
    }

    private String getFormatsPath(AttachmentReference attachRef)
    {
        StringBuilder builder = new StringBuilder("/rest/wikis/");
        builder.append(encodePath(attachRef.extractReference(EntityType.WIKI).getName()));
        for (EntityReference space : attachRef.getDocumentReference().getLastSpaceReference()
            .getReversedReferenceChain()) {
            if (space.getType() == EntityType.SPACE) {
                builder.append("/spaces/").append(encodePath(space.getName()));
            }
        }
        builder.append("/pages/").append(encodePath(attachRef.getDocumentReference().getName()));
        builder.append("/attachments/").append(encodePath(attachRef.getName()));
        return builder.append(FORMATS_SEGMENT).toString();
    }

    private static String encodeQuery(String value)
    {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String encodePath(String value)
    {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    @Override
    public JWT readToken(final String token)
    {
        try {
            Verifier verifier = HMACVerifier.newVerifier(this.onlyOfficeConfiguration.getSecret());
            return JWT.getDecoder().decode(token, verifier);
        } catch (Exception exception) {
            this.logger.warn("Rejected an invalid token. Root cause is: [{}]",
                ExceptionUtils.getRootCauseMessage(exception));
            return null;
        }
    }

    @Override
    public void checkAuthorizationToken() throws SecurityException
    {
        HttpServletRequest request = this.wikiContextProvider.get().getRequest();
        String authHeader = request.getHeader(this.onlyOfficeConfiguration.getAuthorizationHeader());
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
        if (decoded.expiration == null) {
            throw new SecurityException("The token has no expiration.");
        }
        String tokenUrl = getDownloadUrl(decoded);
        if (tokenUrl == null || !matchesCurrentRequest(tokenUrl, request)) {
            throw new SecurityException("The token was not issued for this request.");
        }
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
            if (!tokenUrl.startsWith(getBaseUrl() + '/')) {
                return false;
            }
            URI uri = new URI(tokenUrl);
            String rawPath = uri.getRawPath();
            if (rawPath == null || hasUnsafePathSegments(rawPath)) {
                return false;
            }
            String requestPath = StringUtils.defaultString(request.getServletPath())
                + StringUtils.defaultString(request.getPathInfo());
            return !requestPath.isEmpty() && uri.getPath().endsWith(requestPath)
                && parseQuery(uri.getRawQuery()).equals(parseQuery(request.getQueryString()));
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean hasUnsafePathSegments(String rawPath)
    {
        String lower = rawPath.toLowerCase();
        return lower.contains("..") || lower.contains("//") || lower.contains(";") || lower.contains("\\")
            || lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c") || lower.contains("%3b");
    }

    private static Map<String, List<String>> parseQuery(String rawQuery)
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
            String key = URLDecoder.decode(index < 0 ? pair : pair.substring(0, index), StandardCharsets.UTF_8);
            String value = index < 0 ? "" : URLDecoder.decode(pair.substring(index + 1), StandardCharsets.UTF_8);
            result.computeIfAbsent(key, k -> new ArrayList<>()).add(value);
        }
        return result;
    }
}
