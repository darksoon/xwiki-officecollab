# OfficeCollab for XWiki

Real-time co-editing of Word, Excel and PowerPoint attachments in [XWiki](https://www.xwiki.org) with your own
[ONLYOFFICE Docs](https://github.com/ONLYOFFICE/DocumentServer) server.

OfficeCollab is an independent, LGPL-2.1 licensed fork of the
[XWiki OnlyOffice Connector](https://github.com/xwikisas/application-onlyoffice-connector) 2.6.6 by XWiki SAS.
It is **not** affiliated with or endorsed by XWiki SAS or Ascensio System SIA; "XWiki" and "ONLYOFFICE" are
trademarks of their respective owners. If you need commercial support, consider the original application from the
[XWiki store](https://store.xwiki.com/xwiki/bin/view/Extension/OnlyOfficeConnector) – it funds the people who wrote
most of this code.

## Features

* Edit docx/xlsx/pptx (and odt/ods/odp) attachments in the browser, several users at the same time
* View PDF and other formats, convert legacy formats (doc, xls, ppt, rtf, …) for editing
* "New document / spreadsheet / presentation" buttons below the attachment list
* Saving creates a new attachment version in XWiki
* Optional: open everything read-only (viewer mode)
* `{{officecollab}}` macro: show and co-edit a document directly inside a wiki page
* German, English and French UI

## Differences from the original

* No license check, own identifiers (`de.darksoon.officecollab`, wiki space `OfficeCollabCode`, REST path
  `/rest/officecollab/…`, script service `$services.officecollab`). It can be installed next to the original, but
  you would normally replace it (see *Migrating* below).
* Security hardening:
  * All values rendered by the editor page are escaped for their context (HTML, JavaScript, wiki syntax). This also
    fixes pages with dots or quotes in their name (upstream #60, #87).
  * Creating a file requires edit right and a CSRF token; unsafe file names are refused.
  * The editor token is built on the server: download URL, permissions, user and co-editing key come from XWiki,
    not from the browser. Readers only ever get view tokens. Tokens expire after 24 hours.
  * Download endpoints only accept a Document Server token issued for exactly the requested URL (no path
    traversal, no other host).
  * New setting *XWiki URL as seen by the Document Server* so forged `Host` headers have no effect.
  * All pages with scripts enforce their required rights (script, plus wiki admin where they register wiki-wide
    extensions). Even if a script injection were found, it could not run Groovy or other code that needs
    programming right.
  * `fusionauth-jwt` instead of the unmaintained `prime-jwt`; no demo server or demo secret shipped.
* Page title shown in the current language (upstream #16), global viewer-only option (upstream #108).

## Requirements

* XWiki 15.10 or newer (tested with 17.10.15)
* ONLYOFFICE Docs 8.x–10.x (tested with Community Edition 10.0.0), JWT enabled
* Browsers must reach the Document Server; the Document Server must reach XWiki

## Installation

The easiest way is to add the OfficeCollab extension repository (see [Updates](#updates)) and install
**OfficeCollab** from the Extension Manager. Without it:

1. Download `officecollab-xip-<version>.xip` from the [releases](../../releases) (or build it, see below).
2. Unzip it into `<XWiki permanent directory>/data/extension/repository/` and restart XWiki.
3. Administration → Extensions → search **OfficeCollab** → install (on the whole farm if you use sub-wikis).
4. Administration → Other → **OfficeCollab**:
   * *OnlyOffice server*: URL of the Document Server as reachable from browsers.
   * *XWiki URL as seen by the Document Server*: e.g. `https://wiki.example.com` (with context path, if any).
   * *Server secret*: the Document Server `JWT_SECRET`.
   * *Authorization header*: must match `JWT_HEADER` of the Document Server. Use `AuthorizationJwt`, not
     `Authorization` (XWiki would treat it as a login attempt).

### Document Server (docker compose)

```yaml
onlyoffice:
  image: onlyoffice/documentserver:10.0.0   # pin the version
  environment:
    JWT_ENABLED: "true"
    JWT_SECRET: ${OO_JWT}
    JWT_HEADER: AuthorizationJwt
    ALLOW_PRIVATE_IP_ADDRESS: "true"        # only if XWiki has a private address
```

Saving happens in the browser (download from the Document Server, upload to XWiki), so the Document Server must send
CORS headers for the XWiki origin, e.g. with a small Caddy proxy in front of it:

```
:8081 {
	@preflight method OPTIONS
	header Access-Control-Allow-Origin "https://wiki.example.com"
	header Vary Origin
	header Access-Control-Allow-Methods "GET, POST, OPTIONS"
	header Access-Control-Allow-Headers "Content-Type,X-Requested-With,Cache-Control"
	respond @preflight 204
	reverse_proxy onlyoffice:80 {
		header_up Host {host}
		header_up X-Forwarded-Host {hostport}
	}
}
```

Alternatively use the nginx snippet `onlyoffice-documentserver-docservice.conf`. In production serve both XWiki and
the Document Server over HTTPS (browsers block mixed content).

### Migrating from the original connector

1. Note your settings (server, secret, header), then uninstall *OnlyOffice Connector Application* in the Extension
   Manager.
2. Install OfficeCollab and enter the settings again (Administration → Other → OfficeCollab).

Attachments are untouched; nothing else needs to be migrated.

### Notes

* ONLYOFFICE Docs Community Edition allows 20 simultaneous editor connections.
* Pages whose name contains `/` need `encodedSolidusHandling="passthrough"` (or `decode`) on the Tomcat connector for
  saving through the XWiki REST API (upstream #20).
* The `OfficeCollabCode` pages are protected by XWiki's extension page protection (`extension.xar.protection`); keep it
  enabled so that only administrators can change the configuration and scripts.

## Macro: documents inside a page

```
{{officecollab file="Report.docx"/}}
{{officecollab file="Projects.Budget@Plan.xlsx" height="80vh"/}}
{{officecollab file="Slides.pptx" mode="view"/}}
```

* `file`: an attachment of the current page or a full reference `Space.Page@file`. In the WYSIWYG editor the macro
  dialog offers an attachment picker.
* `height`: e.g. `600px` (default), `80vh`.
* `mode`: `edit` (default) or `view`.

The document opens in the viewer when the page is viewed, so just reading a page never starts an editing session.
With `mode="edit"`, users who may edit the attachment get an *Edit* button that switches the frame to the editor;
several users then edit together. Changes are stored in XWiki only with *Save*: every save creates a new
attachment version, and everybody else on the document is told about it (viewers reload automatically). Leaving
without saving discards the changes; the browser warns about that.
*Full screen* opens the normal editor. In the page editor and in exports only a placeholder with a link is shown.

`mode="view"` only hides the *Edit* button; it is not a permission. Whether someone can edit is always decided by
their edit right on the page that holds the attachment.

## Updates

Every release is also published to a Maven repository on GitHub Pages:
`https://darksoon.github.io/xwiki-officecollab/maven/`. Add it to `xwiki.properties`. Setting
`extension.repositories` replaces the built-in list, so repeat the default repositories:

```
extension.repositories = maven-xwiki:maven:https://nexus.xwiki.org/nexus/content/groups/public/
extension.repositories = store.xwiki.com:xwiki:https://store.xwiki.com/xwiki/rest/
extension.repositories = extensions.xwiki.org:xwiki:https://extensions.xwiki.org/xwiki/rest/
extension.repositories = officecollab:maven:https://darksoon.github.io/xwiki-officecollab/maven/
```

After a restart, Administration → Extensions → *Check for updates* lists new OfficeCollab versions, and they are
installed with one click. Your settings are kept on upgrade.

## Building

```
mvn clean install
```

Needs Java 17 and the XWiki Maven repositories (see `.github/settings.xml`). The package is
`officecollab-xip/target/officecollab-xip-<version>.xip`. Every push is built and tested by GitHub Actions; tags
`v*` publish a release with the `.xip` attached and update the extension repository. To release, push a tag
such as `v1.0.1`; the version is taken from the tag.

## License

LGPL 2.1, see [LICENSE](LICENSE). Changes compared to the original are listed in [NOTICE](NOTICE) and the git history.
