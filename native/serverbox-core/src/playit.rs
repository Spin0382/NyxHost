//! Tunnel address parsing behind com.serverbox.tunnel.PlayitStatus.
//!
//! `playit-cli status` prints several URLs (api, dashboard, claim) next to the real
//! tunnel host, so the rule is: first host that ends in one of the playit domains, is not
//! a bare domain and is not one of the site/API prefixes. Hand-rolled instead of a regex
//! crate: this file is the only regex-shaped rule in the core.

const SUFFIXES: [&str; 3] = ["playit.gg", "played.gg", "ply.gg"];
const EXCLUDED_HOSTS: [&str; 3] = ["playit.gg", "played.gg", "ply.gg"];
const EXCLUDED_PREFIXES: [&str; 5] = ["api.", "www.", "account.", "dashboard.", "claim."];

fn is_host_char(b: u8) -> bool {
    b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'.' || b == b'-'
}

/// Every label non-empty, and only [a-z0-9-] inside labels.
fn valid_host(host: &str) -> bool {
    !host.is_empty()
        && host.split('.').all(|label| {
            !label.is_empty()
                && label.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'-')
        })
        && host.contains('.')
}

pub fn address(raw: &str) -> Option<String> {
    let lower = raw.to_ascii_lowercase();
    let bytes = lower.as_bytes();
    let mut start = 0usize;
    while start < bytes.len() {
        if !is_host_char(bytes[start]) {
            start += 1;
            continue;
        }
        let mut end = start;
        while end < bytes.len() && is_host_char(bytes[end]) {
            end += 1;
        }
        // Trim separators that bleeding into the next sentence would leave behind.
        let mut host_end = end;
        while host_end > start && (bytes[host_end - 1] == b'.' || bytes[host_end - 1] == b'-') {
            host_end -= 1;
        }
        let host = &lower[start..host_end];
        if SUFFIXES.iter().any(|suffix| host.ends_with(suffix))
            && valid_host(host)
            && !EXCLUDED_HOSTS.contains(&host)
            && !EXCLUDED_PREFIXES.iter().any(|prefix| host.starts_with(prefix))
        {
            // Keep the original casing in what the UI shows.
            let mut result = raw[start..host_end].to_string();
            if host_end < bytes.len() && bytes[host_end] == b':' {
                let mut port_end = host_end + 1;
                while port_end < bytes.len() && bytes[port_end].is_ascii_digit() {
                    port_end += 1;
                }
                if port_end > host_end + 1 {
                    result.push_str(&raw[host_end..port_end]);
                }
            }
            return Some(result);
        }
        start = end;
    }
    None
}

#[cfg(test)]
mod tests {
    use super::address;

    #[test]
    fn new_ply_gg_tunnels_are_detected() {
        assert_eq!(
            address("Address: practically-streamline.tun.ply.gg:6047").as_deref(),
            Some("practically-streamline.tun.ply.gg:6047")
        );
        assert_eq!(address("my-server.tun.ply.gg").as_deref(), Some("my-server.tun.ply.gg"));
    }

    #[test]
    fn legacy_playit_hosts_are_still_detected() {
        assert_eq!(
            address("Tunnels:\n  mc.example.auto.playit.gg:25565").as_deref(),
            Some("mc.example.auto.playit.gg:25565")
        );
        assert_eq!(
            address("my-server.at.played.gg:19132").as_deref(),
            Some("my-server.at.played.gg:19132")
        );
    }

    #[test]
    fn website_and_api_hosts_are_not_tunnel_addresses() {
        assert_eq!(address("https://api.playit.gg/v1/agents"), None);
        assert_eq!(address("https://playit.gg/account"), None);
        assert_eq!(address("claim.playit.gg"), None);
        assert_eq!(address("Phase: Running\nSecret configured: true"), None);
    }

    #[test]
    fn keeps_the_original_case_and_skips_a_missing_port() {
        assert_eq!(
            address("Address: My-Server.Tun.Ply.GG").as_deref(),
            Some("My-Server.Tun.Ply.GG")
        );
        assert_eq!(
            address("see https://dashboard.playit.gg then x.tun.ply.gg:1024.").as_deref(),
            Some("x.tun.ply.gg:1024")
        );
    }
}
