#pragma once

// PiMaps: own OpenStreetMap OAuth2 application. The client ids come from the build (CMake -DPIMAPS_OSM_CLIENT_ID=...
// and -DPIMAPS_OSM_CLIENT_ID_DEV=..., filled by Gradle from the properties or environment variables with the same
// names). Empty: OSM login and the editor are hidden in the app; there is no fallback to the CoMaps application.
#ifndef PIMAPS_OSM_CLIENT_ID
#define PIMAPS_OSM_CLIENT_ID ""
#endif
#ifndef PIMAPS_OSM_CLIENT_ID_DEV
#define PIMAPS_OSM_CLIENT_ID_DEV ""
#endif
#define OSM_OAUTH2_REDIRECT_URI "pimaps://oauth2/osm/callback"
#define OSM_OAUTH2_SCOPE "read_prefs write_api write_notes"
#define OSM_OAUTH2_CLIENT_ID_PROD PIMAPS_OSM_CLIENT_ID
#define OSM_OAUTH2_CLIENT_ID_DEV PIMAPS_OSM_CLIENT_ID_DEV
#define OSM_OAUTH2_BASE_URL_PROD "https://www.openstreetmap.org"
#define OSM_OAUTH2_API_URL_PROD "https://api.openstreetmap.org"
#define OSM_OAUTH2_BASE_URL_DEV "https://master.apis.dev.openstreetmap.org"

#define MWM_GEOLOCATION_SERVER ""
#define DIFF_LIST_URL ""
#define METASERVER_URL "https://cdn-us-1.comaps.app"
#define DEFAULT_URLS_JSON R"([ "https://comaps.firewall-gateway.de/", "https://cdn-us-2.comaps.tech/", "https://cdn-fi-1.comaps.app/", "https://comaps.openstreetmap.fr/", "https://comaps-it1.unfoxo.it/", "https://comaps-cdn.s3-website.cloud.ru/", "https://mapgen-fi-1.comaps.app/" ])"
#define DEFAULT_CONNECTION_CHECK_IP "151.101.195.52"  // For now the IP of comaps.app (Fastly CDN)
#define USER_BINDING_PKCS12 ""
#define USER_BINDING_PKCS12_PASSWORD ""
#define COUNTRIES_TXT_SIGNATURE_HEX "91c0a9f6aa182371f047e256ab46489211acc2b51b13197fbe8c94eaa9749c7b"

// The app is compatible with maps belonging to the following or earlier map series:
#define MAP_SERIES "2026.10.27"
