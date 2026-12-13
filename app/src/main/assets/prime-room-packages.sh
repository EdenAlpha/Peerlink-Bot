# Used by room preparation and by the match worker running under Prime.
room_packages() (
  mode=$1
  query() {
    if [ "$mode" != prepare ]; then
      timeout -k 1 5 "$@"
    else
      "$@"
    fi
  }
  user_id=${2:-}
  if [ -z "$user_id" ]; then user_id=$(query am get-current-user) || exit $?; fi
  downloaded=$(query pm list packages -3 --user "$user_id") || exit $?
  installed=$(query pm list packages -U --user "$user_id") || exit $?

  resolve() { query cmd package resolve-activity --components --user "$user_id" "$@"; }
  home=$(resolve -a android.intent.action.MAIN -c android.intent.category.HOME) || exit $?
  dialer=$(resolve -a android.intent.action.DIAL -d tel:) || exit $?
  sms=$(resolve -a android.intent.action.SENDTO -d smsto:) || exit $?
  keyboard=$(query settings --user "$user_id" get secure default_input_method) || exit $?
  accessibility=$(query settings --user "$user_id" get secure enabled_accessibility_services) || exit $?
  always_on_vpn=$(query settings --user "$user_id" get secure always_on_vpn_app) || exit $?
  vpn_services=$(query cmd package query-services --components --user "$user_id" -a android.net.VpnService) || exit $?
  admins=$(query cmd package query-receivers --components --user "$user_id" -a android.app.action.DEVICE_ADMIN_ENABLED) || exit $?
  # Cell broadcast can be a vendor package, a Play system update, or an
  # app with a shared UID. Discover its handlers before building either list.
  alerts=$(query cmd package query-receivers --components --user "$user_id" -a android.provider.Telephony.SMS_EMERGENCY_CB_RECEIVED) || exit $?
  broadcast=$(query cmd package query-services --components --user "$user_id" -a android.telephony.CellBroadcastService) || exit $?
  protected=$(
    printf '%s\n' android com.android.systemui com.android.phone com.android.providers.settings \
      com.android.permissioncontroller com.google.android.permissioncontroller com.android.settings \
      com.peerlink.app com.peerlink.app.enginetest com.peerlink.app.preview.enginetest \
      jp.konami.pesam moe.shizuku.privileged.api \
      com.android.vending com.google.android.gms com.google.android.play.games
    printf '%s\n' "$home" "$dialer" "$sms" "$keyboard" "$accessibility" "$always_on_vpn/" "$vpn_services" "$admins" |
      tr ':' '\n' | awk -F/ 'NF > 1 { sub(/^[[:space:]]+/, "", $1); print $1 }'
  )

  optional='com.google.android.youtube com.android.chrome com.google.android.apps.photos com.google.android.apps.maps com.google.android.gm com.google.android.apps.docs com.google.android.apps.youtube.music com.transsion.aivoiceassistant com.transsnet.store com.facebook.services com.facebook.appmanager com.facebook.system com.instagram.android com.zhiliaoapp.musically com.zhiliaoapp.musically.go com.ss.android.ugc.trill'

  printf '%s\n' '#downloaded' "$downloaded" '#keep' "$protected" '#alerts' "$alerts" "$broadcast" '#installed' "$installed" |
  awk -v optional="$optional" -v mode="$mode" -v user="$user_id" '
    BEGIN {
      n = split(optional, names, " ")
      for (i = 1; i <= n; i++) optional_app[names[i]] = 1
    }
    /^#/ { section = $0; next }
    section == "#downloaded" && /^package:/ { downloaded[substr($1, 9)] = 1; next }
    section == "#keep" && NF == 1 { keep[$1] = 1; next }
    section == "#alerts" && index($1, "/") > 1 {
      alert[substr($1, 1, index($1, "/") - 1)] = 1
      next
    }
    section == "#installed" && /^package:/ && $2 ~ /^uid:[0-9]+$/ {
      name = substr($1, 9)
      uid[name] = substr($2, 5)
      # Some versions hide privileged handlers from shell resolution.
      if (tolower(name) ~ /(cellbroadcast|cell_broadcast|emergency|wirelessalert|cmasreceiver|publicwarning)/)
        alert[name] = 1
    }
    END {
      # Exclude every alias of a warning handler, including shared system
      # UIDs. Unrelated system services retain their existing checks.
      for (pkg in alert) if (pkg in uid) alert_uid[uid[pkg]] = 1
      for (pkg in keep) {
        if (pkg in uid && pkg != "com.google.android.gms") protected_uid[uid[pkg]] = 1
      }
      for (pkg in uid) {
        owners[uid[pkg]]++
      }
      for (pkg in uid) {
        id = uid[pkg]
        appid = id % 100000
        if (id in alert_uid || int(id / 100000) != user || pkg !~ /^[A-Za-z][A-Za-z0-9_.]*$/) continue
        if (mode == "quiet-plan" && pkg == "com.google.android.gms" &&
            appid >= 10000 && appid <= 19999 && !(id in protected_uid)) {
          print id, pkg, (owners[id] == 1 ? "google" : "google-shared")
          continue
        }
        if (pkg in keep) continue
        if (mode == "quiet-plan" && appid == 1000) {
          # Only a privately owned, cached app PID may use this path.
          print id, pkg, "shared"
          continue
        }
        if (appid < 10000 || appid > 19999 || id in protected_uid ||
            ("com.google.android.gms" in uid && id == uid["com.google.android.gms"])) continue
        known_app = (pkg in downloaded || pkg in optional_app)
        if (mode == "prepare") {
          if (known_app && owners[id] == 1) print pkg
        } else {
          print id, pkg, (owners[id] > 1 ? "shared" : (known_app ? "app" : "system"))
        }
      }
    }
  '
)
