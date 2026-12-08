# OnlyOffice Connector for XWiki – Community Fork

Unofficial community fork of the LGPL-2.1 licensed
[XWiki OnlyOffice Connector](https://github.com/xwikisas/application-onlyoffice-connector) (based on release 2.6.6).
It is **not** affiliated with or endorsed by XWiki SAS or Ascensio System SIA. "XWiki" and "ONLYOFFICE" are
trademarks of their respective owners.

Edit and co-edit Word, Excel and PowerPoint attachments (docx/xlsx/pptx, odt/ods/odp, conversion of older formats)
directly in XWiki with your own [ONLYOFFICE Docs](https://github.com/ONLYOFFICE/DocumentServer) server.

If you need commercial support, consider the original application from the
[XWiki store](https://store.xwiki.com/xwiki/bin/view/Extension/OnlyOfficeConnector) – it funds the people who wrote
this code.

## Differences from upstream 2.6.6

* No license check (the licensing dependency and the admin-page license block were removed). Everything else in the
  user-facing feature set is unchanged.
* Maven groupId `de.homelab.onlyoffice-connector`, so it can be told apart from the original.
* Hardening:
  * All request and document values rendered by the editor page are escaped for their context (HTML, JavaScript,
    wiki syntax).
  * Creating a new file requires edit right and a valid CSRF token; file names with path separators or control
    characters are refused.
  * Editor tokens are only signed for an editor configuration whose document URL points to the requested
    attachment on this wiki, and they expire after 24 hours.
  * Download endpoints only accept a Document Server token issued for exactly the requested URL.
  * JWT library switched from the unmaintained `prime-jwt` to `fusionauth-jwt`.
  * The shipped configuration no longer points to the public demo server or contains a demo secret.
  * Missing attachments return 404, missing edit right returns 403.

## Installation

1. Build: `mvn clean install` (needs the XWiki and XWiki SAS Maven repositories; see `pom.xml`). The installable
   package is `application-onlyoffice-connector-xip/target/*.xip`.
2. Unzip the `.xip` into `<permanent directory>/data/extension/repository/` of your XWiki instance and restart it.
3. Install `de.homelab.onlyoffice-connector:application-onlyoffice-connector-ui` from the Extension Manager
   (Administration → Extensions → search "OnlyOffice Connector (Community Fork)").
4. Configure under Administration → Other → OnlyOffice Connector:
   * **OnlyOffice server**: URL of your Document Server as reachable from browsers.
   * **Server secret**: the Document Server `JWT_SECRET`.
   * **Authorization header**: must match the Document Server `JWT_HEADER` (default here `AuthorizationJwt`; do not
     use `Authorization`, XWiki would treat it as a login attempt).

### Document Server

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
CORS headers for the XWiki origin, e.g. with a small proxy in front of it (Caddy):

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

Alternatively use the nginx snippet `onlyoffice-documentserver-docservice.conf`. Serve XWiki and the Document Server
over HTTPS in production (both, or browsers block mixed content).

Tested with XWiki 17.10.15 and ONLYOFFICE Docs Community 10.0.0.

## License

LGPL 2.1, see [LICENSE](LICENSE). Modifications are listed above and in [NOTICE](NOTICE).
