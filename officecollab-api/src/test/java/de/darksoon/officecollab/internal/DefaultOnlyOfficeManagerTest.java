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

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import javax.inject.Named;
import javax.inject.Provider;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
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
import org.xwiki.test.LogLevel;
import org.xwiki.test.junit5.LogCaptureExtension;
import org.xwiki.test.junit5.mockito.ComponentTest;
import org.xwiki.test.junit5.mockito.InjectMockComponents;
import org.xwiki.test.junit5.mockito.MockComponent;

import com.xpn.xwiki.XWiki;
import com.xpn.xwiki.XWikiContext;
import com.xpn.xwiki.doc.XWikiAttachment;
import com.xpn.xwiki.doc.XWikiDocument;
import com.xpn.xwiki.web.XWikiRequest;

import de.darksoon.officecollab.configuration.OnlyOfficeConfiguration;
import io.fusionauth.jwt.domain.JWT;
import io.fusionauth.jwt.hmac.HMACSigner;
import io.fusionauth.jwt.hmac.HMACVerifier;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link DefaultOnlyOfficeManager}.
 *
 * @version $Id$
 */
@ComponentTest
class DefaultOnlyOfficeManagerTest
{
    private static final String SECRET = "0123456789abcdef0123456789abcdef";

    private static final String HEADER = "AuthorizationJwt";

    private static final String BASE = "http://wiki.example.org:8080";

    private static final String REF = "xwiki:Sandbox.Test@Report.docx";

    private static final String REF_ENCODED = "xwiki%3ASandbox.Test%40Report.docx";

    private static final String CONTENT_URL = BASE + "/rest/officecollab/attachment/content?attach_ref=" + REF_ENCODED;

    @RegisterExtension
    private LogCaptureExtension logCapture = new LogCaptureExtension(LogLevel.WARN);

    @InjectMockComponents
    private DefaultOnlyOfficeManager manager;

    @MockComponent
    private OnlyOfficeConfiguration configuration;

    @MockComponent
    private ContextualAuthorizationManager authorization;

    @MockComponent
    private AttachmentReferenceResolver<String> resolver;

    @MockComponent
    private EntityReferenceSerializer<String> serializer;

    @MockComponent
    private Provider<EntityChannelStore> channelStoreProvider;

    @MockComponent
    @Named("xwikicfg")
    private ConfigurationSource xwikiCfg;

    @MockComponent
    private Provider<XWikiContext> contextProvider;

    private EntityChannelStore channelStore;

    private XWikiRequest request;

    @BeforeEach
    void setUp()
    {
        when(this.configuration.getSecret()).thenReturn(SECRET);
        when(this.configuration.getAuthorizationHeader()).thenReturn(HEADER);
        when(this.configuration.getXWikiUrl()).thenReturn(BASE + "/");
        when(this.xwikiCfg.getProperty("xwiki.home", "")).thenReturn("");
        when(this.resolver.resolve(anyString())).thenAnswer(i -> parse(i.getArgument(0)));
        when(this.serializer.serialize(any())).thenAnswer(i -> serialize(i.getArgument(0)));
        when(this.authorization.hasAccess(any(), any())).thenReturn(true);
        this.channelStore = mock(EntityChannelStore.class);
        when(this.channelStoreProvider.get()).thenReturn(this.channelStore);
        when(this.channelStore.getChannel(any(), anyList())).thenReturn(Optional.empty());

        XWikiContext context = mock(XWikiContext.class);
        XWiki wiki = mock(XWiki.class);
        this.request = mock(XWikiRequest.class);
        DocumentReference user = new DocumentReference("xwiki", "XWiki", "Alice");
        when(this.contextProvider.get()).thenReturn(context);
        when(context.getRequest()).thenReturn(this.request);
        when(context.getUserReference()).thenReturn(user);
        when(context.getWiki()).thenReturn(wiki);
        when(wiki.getPlainUserName(user, context)).thenReturn("Alice Example");
        this.wiki = wiki;
        this.context = context;
    }

    private XWiki wiki;

    private XWikiContext context;

    private void attachmentVersion(String version) throws Exception
    {
        XWikiDocument document = mock(XWikiDocument.class);
        XWikiAttachment attachment = mock(XWikiAttachment.class);
        when(this.wiki.getDocument(parse(REF).getDocumentReference(), this.context)).thenReturn(document);
        when(document.getAttachment(parse(REF).getName())).thenReturn(attachment);
        when(attachment.getVersion()).thenReturn(version);
    }

    /** Minimal parser for "wiki:Space.Page@file". */
    private static AttachmentReference parse(String value)
    {
        String wiki = value.substring(0, value.indexOf(':'));
        String doc = value.substring(value.indexOf(':') + 1, value.indexOf('@'));
        int dot = doc.lastIndexOf('.');
        return new AttachmentReference(value.substring(value.indexOf('@') + 1),
            new DocumentReference(wiki, doc.substring(0, dot), doc.substring(dot + 1)));
    }

    private static String serialize(EntityReference reference)
    {
        if (reference.getType() == EntityType.ATTACHMENT) {
            DocumentReference doc = new AttachmentReference(reference).getDocumentReference();
            return doc.getWikiReference().getName() + ':' + doc.getLastSpaceReference().getName() + '.'
                + doc.getName() + '@' + reference.getName();
        }
        DocumentReference doc = new DocumentReference(reference);
        return doc.getWikiReference().getName() + ':' + doc.getLastSpaceReference().getName() + '.' + doc.getName();
    }

    private static Map<String, Object> clientConfig(String url, Object edit, String key)
    {
        Map<String, Object> document = new HashMap<>();
        document.put("attachRef", REF);
        document.put("url", url);
        document.put("key", key);
        document.put("title", "<img src=x>");
        if (edit != null) {
            Map<String, Object> permissions = new HashMap<>();
            permissions.put("edit", edit);
            document.put("permissions", permissions);
        }
        Map<String, Object> user = new HashMap<>();
        user.put("id", "xwiki:XWiki.Admin");
        user.put("name", "Admin");
        Map<String, Object> editorConfig = new HashMap<>();
        editorConfig.put("lang", "de");
        editorConfig.put("user", user);
        editorConfig.put("callbackUrl", "http://evil.example/");
        Map<String, Object> config = new HashMap<>();
        config.put("type", "desktop");
        config.put("documentType", "word");
        config.put("document", document);
        config.put("editorConfig", editorConfig);
        config.put("url", "http://evil.example/");
        config.put("payload", new HashMap<>());
        return config;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> claims(String token)
    {
        assertTrue(!token.isEmpty(), "expected a token");
        return JWT.getDecoder().decode(token, HMACVerifier.newVerifier(SECRET)).getAllClaims();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Map<String, Object> parent, String key)
    {
        return (Map<String, Object>) parent.get(key);
    }

    // createToken

    @Test
    void editorTokenIsBuiltOnTheServer()
    {
        Map<String, Object> claims = claims(this.manager.createToken(clientConfig("http://evil.example/x", true,
            "someKey")));

        Map<String, Object> document = map(claims, "document");
        assertEquals(CONTENT_URL, document.get("url"));
        assertEquals("Report.docx", document.get("title"));
        assertEquals("docx", document.get("fileType"));
        assertNotEquals("someKey", document.get("key"));
        assertEquals(Boolean.TRUE, map(document, "permissions").get("edit"));
        Map<String, Object> editorConfig = map(claims, "editorConfig");
        assertEquals("edit", editorConfig.get("mode"));
        assertEquals("de", editorConfig.get("lang"));
        assertEquals("xwiki:XWiki.Alice", map(editorConfig, "user").get("id"));
        assertEquals("Alice Example", map(editorConfig, "user").get("name"));
        assertTrue(!editorConfig.containsKey("callbackUrl"));
        assertTrue(!claims.containsKey("url") && !claims.containsKey("payload"));
        Object exp = claims.get("exp");
        long expSeconds = exp instanceof ZonedDateTime ? ((ZonedDateTime) exp).toEpochSecond() : ((Number) exp).longValue();
        assertTrue(ZonedDateTime.now(ZoneOffset.UTC).plusHours(23).toEpochSecond() < expSeconds);
    }

    @Test
    void readersOnlyGetViewTokens()
    {
        when(this.authorization.hasAccess(eq(Right.EDIT), any())).thenReturn(false);
        // Missing permissions, review or comment would mean "edit" for the Document Server.
        for (Object edit : new Object[] { true, null, "yes" }) {
            Map<String, Object> claims = claims(this.manager.createToken(clientConfig(CONTENT_URL, edit, null)));
            Map<String, Object> permissions = map(map(claims, "document"), "permissions");
            assertEquals(Boolean.FALSE, permissions.get("edit"));
            assertEquals(Boolean.FALSE, permissions.get("review"));
            assertEquals(Boolean.FALSE, permissions.get("comment"));
            assertEquals(Boolean.FALSE, permissions.get("fillForms"));
            assertEquals("view", map(claims, "editorConfig").get("mode"));
        }
    }

    @Test
    void viewOnlyConfigurationWins()
    {
        when(this.configuration.isViewOnly()).thenReturn(true);
        Map<String, Object> claims = claims(this.manager.createToken(clientConfig(CONTENT_URL, true, null)));
        assertEquals(Boolean.FALSE, map(map(claims, "document"), "permissions").get("edit"));
    }

    @Test
    void noTokenWithoutViewRight()
    {
        when(this.authorization.hasAccess(eq(Right.VIEW), any())).thenReturn(false);
        assertEquals("", this.manager.createToken(clientConfig(CONTENT_URL, false, null)));
        assertTrue(this.logCapture.getMessage(0).startsWith("Token creation refused"));
    }

    @Test
    void noTokenForGarbage()
    {
        assertEquals("", this.manager.createToken(null));
        assertEquals("", this.manager.createToken(new HashMap<>()));
    }

    @Test
    void pathTraversalInFormatsUrlIsIgnored()
    {
        String evil = BASE + "/rest/wikis/xwiki/spaces/Sandbox/pages/Test/attachments/Report.docx"
            + "/officecollab-formats/../../../../../../rest/officecollab/attachment/content?attach_ref=xwiki:S.P@x.pdf";
        Map<String, Object> claims = claims(this.manager.createToken(clientConfig(evil, false, null)));
        assertEquals(CONTENT_URL, map(claims, "document").get("url"));
    }

    @Test
    void formatsUrlIsRebuiltForTheSameAttachment()
    {
        String requested = "http://anything/x/officecollab-formats/odt?fallback=true";
        Map<String, Object> claims = claims(this.manager.createToken(clientConfig(requested, false, null)));
        assertEquals(BASE + "/rest/wikis/xwiki/spaces/Sandbox/pages/Test/attachments/Report.docx"
            + "/officecollab-formats/odt?fallback=true", map(claims, "document").get("url"));
    }

    @Test
    void onlyTheChannelKeyOfThisAttachmentIsReused() throws Exception
    {
        EntityChannel channel = new EntityChannel(parse(REF).getDocumentReference(), null, "channelKey123");
        when(this.channelStore.getChannel(eq(parse(REF).getDocumentReference()), anyList()))
            .thenReturn(Optional.of(channel));
        attachmentVersion("1.3");

        assertEquals("channelKey123_v1-3",
            map(claims(this.manager.createToken(clientConfig(CONTENT_URL, true, "channelKey123"))), "document")
                .get("key"));
        assertNotEquals("otherDocumentKey",
            map(claims(this.manager.createToken(clientConfig(CONTENT_URL, true, "otherDocumentKey"))), "document")
                .get("key"));
    }

    @Test
    void aSavedVersionGetsANewKey() throws Exception
    {
        EntityChannel channel = new EntityChannel(parse(REF).getDocumentReference(), null, "channelKey123");
        when(this.channelStore.getChannel(eq(parse(REF).getDocumentReference()), anyList()))
            .thenReturn(Optional.of(channel));
        attachmentVersion("1.3");
        Object before = map(claims(this.manager.createToken(clientConfig(CONTENT_URL, true, "channelKey123"))),
            "document").get("key");
        attachmentVersion("1.4");
        Object after = map(claims(this.manager.createToken(clientConfig(CONTENT_URL, true, "channelKey123"))),
            "document").get("key");
        assertEquals("channelKey123_v1-4", after);
        assertNotEquals(before, after);
    }

    @Test
    void forgedHostHeaderDoesNotChangeTheUrlWhenConfigured()
    {
        when(this.request.getRequestURL()).thenAnswer(i -> new StringBuffer("http://192.168.0.1/bin/get/X/Y"));
        when(this.request.getRequestURI()).thenReturn("/bin/get/X/Y");
        Map<String, Object> claims = claims(this.manager.createToken(clientConfig(CONTENT_URL, false, null)));
        assertEquals(CONTENT_URL, map(claims, "document").get("url"));
    }

    // checkAuthorizationToken

    private void downloadRequest(String query, String authHeader)
    {
        when(this.request.getServletPath()).thenReturn("/rest");
        when(this.request.getPathInfo()).thenReturn("/officecollab/attachment/content");
        when(this.request.getQueryString()).thenReturn(query);
        when(this.request.getHeader(HEADER)).thenReturn(authHeader);
    }

    private static String dsToken(String url, String secret, ZonedDateTime expiration)
    {
        JWT jwt = new JWT();
        Map<String, Object> payload = new HashMap<>();
        payload.put("url", url);
        jwt.addClaim("payload", payload);
        jwt.setExpiration(expiration);
        return JWT.getEncoder().encode(jwt, HMACSigner.newSHA256Signer(secret));
    }

    private static ZonedDateTime soon()
    {
        return ZonedDateTime.now(ZoneOffset.UTC).plusMinutes(5);
    }

    @Test
    void downloadTokenForExactUrlAccepted()
    {
        downloadRequest("attach_ref=" + REF_ENCODED, "Bearer " + dsToken(CONTENT_URL, SECRET, soon()));
        assertDoesNotThrow(() -> this.manager.checkAuthorizationToken());
    }

    @Test
    void downloadTokenForOtherAttachmentRejected()
    {
        downloadRequest("attach_ref=xwiki%3ASecret.Page%40Salaries.xlsx",
            "Bearer " + dsToken(CONTENT_URL, SECRET, soon()));
        assertThrows(SecurityException.class, () -> this.manager.checkAuthorizationToken());
    }

    @Test
    void downloadTokenWithTraversalRejected()
    {
        String evil = BASE + "/rest/wikis/xwiki/spaces/Mine/pages/P/attachments/a.docx/officecollab-formats/"
            + "../../../../../../../rest/officecollab/attachment/content?attach_ref=" + REF_ENCODED;
        downloadRequest("attach_ref=" + REF_ENCODED, "Bearer " + dsToken(evil, SECRET, soon()));
        assertThrows(SecurityException.class, () -> this.manager.checkAuthorizationToken());

        String encoded = BASE + "/rest/x/%2e%2e/officecollab/attachment/content?attach_ref=" + REF_ENCODED;
        downloadRequest("attach_ref=" + REF_ENCODED, "Bearer " + dsToken(encoded, SECRET, soon()));
        assertThrows(SecurityException.class, () -> this.manager.checkAuthorizationToken());
    }

    @Test
    void downloadTokenForOtherHostRejected()
    {
        String other = "http://evil.example/rest/officecollab/attachment/content?attach_ref=" + REF_ENCODED;
        downloadRequest("attach_ref=" + REF_ENCODED, "Bearer " + dsToken(other, SECRET, soon()));
        assertThrows(SecurityException.class, () -> this.manager.checkAuthorizationToken());
    }

    @Test
    void editorTokenRejectedForDownload()
    {
        String editorToken = this.manager.createToken(clientConfig(CONTENT_URL, false, null));
        downloadRequest("attach_ref=" + REF_ENCODED, "Bearer " + editorToken);
        assertThrows(SecurityException.class, () -> this.manager.checkAuthorizationToken());
    }

    @Test
    void invalidDownloadTokensRejected()
    {
        downloadRequest("attach_ref=" + REF_ENCODED, null);
        assertThrows(SecurityException.class, () -> this.manager.checkAuthorizationToken());

        downloadRequest("attach_ref=" + REF_ENCODED, dsToken(CONTENT_URL, SECRET, soon()));
        assertThrows(SecurityException.class, () -> this.manager.checkAuthorizationToken());

        downloadRequest("attach_ref=" + REF_ENCODED,
            "Bearer " + dsToken(CONTENT_URL, "another-secret-another-secret-12", soon()));
        assertThrows(SecurityException.class, () -> this.manager.checkAuthorizationToken());

        downloadRequest("attach_ref=" + REF_ENCODED,
            "Bearer " + dsToken(CONTENT_URL, SECRET, ZonedDateTime.now(ZoneOffset.UTC).minusMinutes(1)));
        assertThrows(SecurityException.class, () -> this.manager.checkAuthorizationToken());

        downloadRequest("attach_ref=" + REF_ENCODED, "Bearer " + dsToken(CONTENT_URL, SECRET, null));
        assertThrows(SecurityException.class, () -> this.manager.checkAuthorizationToken());

        String unsigned = "eyJhbGciOiJub25lIiwidHlwIjoiSldUIn0." + Base64.getUrlEncoder().withoutPadding()
            .encodeToString(("{\"payload\":{\"url\":\"" + CONTENT_URL + "\"}}").getBytes()) + ".";
        downloadRequest("attach_ref=" + REF_ENCODED, "Bearer " + unsigned);
        assertThrows(SecurityException.class, () -> this.manager.checkAuthorizationToken());

        for (int i = 0; i < this.logCapture.size(); i++) {
            assertTrue(this.logCapture.getMessage(i).startsWith("Rejected an invalid token"));
        }
    }
}
