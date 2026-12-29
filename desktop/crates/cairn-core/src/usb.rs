//! Finds a phone on the other end of a USB cable. With USB tethering on, the phone is the gateway
//! of a small private network that exists only on the cable. This computer opens the connection to
//! it, so an inbound firewall rule is not needed; the handshake decides whether it is trusted.

use std::net::{Ipv4Addr, SocketAddr};

/// The port the phone listens on, on the cable network only.
pub const PORT: u16 = 47813;

/// Addresses of phones sharing a network over USB.
pub fn phones() -> Vec<SocketAddr> {
    // Lets automated checks stand in for a cable. Release builds ignore it.
    #[cfg(debug_assertions)]
    if let Some(phone) = std::env::var("CAIRN_TEST_USB")
        .ok()
        .and_then(|v| v.parse().ok())
    {
        return vec![phone];
    }
    platform::phones()
        .into_iter()
        .map(|ip| SocketAddr::from((ip, PORT)))
        .collect()
}

/// How Windows describes the adapters Android phones create.
#[cfg(any(windows, test))]
fn is_phone_adapter(description: &str) -> bool {
    let d = description.to_lowercase();
    ["remote ndis", "rndis", "usbncm", "usb ncm", "cdc ncm"]
        .iter()
        .any(|k| d.contains(k))
}

/// Default gateways per interface from Linux's routing table.
#[cfg(any(target_os = "linux", test))]
fn gateways(table: &str) -> Vec<(String, Ipv4Addr)> {
    table
        .lines()
        .skip(1)
        .filter_map(|l| {
            let mut f = l.split_whitespace();
            let (name, destination, gateway) = (f.next()?, f.next()?, f.next()?);
            let g = u32::from_str_radix(gateway, 16).ok()?;
            (destination == "00000000" && g != 0)
                .then(|| (name.to_string(), Ipv4Addr::from(g.to_le_bytes())))
        })
        .collect()
}

#[cfg(windows)]
mod platform {
    use super::*;
    use windows_sys::Win32::NetworkManagement::IpHelper::{
        GAA_FLAG_INCLUDE_GATEWAYS, GAA_FLAG_SKIP_ANYCAST, GAA_FLAG_SKIP_MULTICAST,
        GetAdaptersAddresses, IP_ADAPTER_ADDRESSES_LH,
    };
    use windows_sys::Win32::Networking::WinSock::{AF_INET, SOCKADDR_IN, SOCKET_ADDRESS};

    unsafe fn ipv4(a: &SOCKET_ADDRESS) -> Option<Ipv4Addr> {
        unsafe {
            if a.lpSockaddr.is_null() || (*a.lpSockaddr).sa_family != AF_INET {
                return None;
            }
            let raw = (*(a.lpSockaddr as *const SOCKADDR_IN)).sin_addr.S_un.S_addr;
            Some(Ipv4Addr::from(raw.to_ne_bytes())).filter(|a| !a.is_unspecified())
        }
    }

    pub fn phones() -> Vec<Ipv4Addr> {
        let mut out = Vec::new();
        let mut size = 32 * 1024u32;
        for _ in 0..3 {
            // u64 elements keep the buffer aligned for the structures Windows writes into it.
            let mut buffer = vec![0u64; size as usize / 8 + 1];
            let first = buffer.as_mut_ptr() as *mut IP_ADAPTER_ADDRESSES_LH;
            let code = unsafe {
                GetAdaptersAddresses(
                    AF_INET as u32,
                    GAA_FLAG_INCLUDE_GATEWAYS | GAA_FLAG_SKIP_ANYCAST | GAA_FLAG_SKIP_MULTICAST,
                    std::ptr::null(),
                    first,
                    &mut size,
                )
            };
            if code == 111 {
                continue; // The buffer was too small; `size` now holds what is needed.
            }
            if code != 0 {
                return out;
            }
            let mut at = first as *const IP_ADAPTER_ADDRESSES_LH;
            while !at.is_null() {
                let a = unsafe { &*at };
                let mut text = Vec::new();
                let mut c = a.Description;
                unsafe {
                    while !c.is_null() && *c != 0 && text.len() < 256 {
                        text.push(*c);
                        c = c.add(1);
                    }
                }
                if a.OperStatus == 1 && is_phone_adapter(&String::from_utf16_lossy(&text)) {
                    let found = unsafe {
                        a.FirstGatewayAddress
                            .as_ref()
                            .and_then(|g| ipv4(&g.Address))
                            .or_else(|| ipv4(&a.Dhcpv4Server))
                    };
                    out.extend(found);
                }
                at = a.Next;
            }
            return out;
        }
        out
    }
}

#[cfg(target_os = "linux")]
mod platform {
    use super::*;

    pub fn phones() -> Vec<Ipv4Addr> {
        let table = std::fs::read_to_string("/proc/net/route").unwrap_or_default();
        gateways(&table)
            .into_iter()
            .filter(|(name, _)| {
                std::fs::read_link(format!("/sys/class/net/{name}/device/driver"))
                    .ok()
                    .and_then(|p| Some(p.file_name()?.to_string_lossy().into_owned()))
                    .is_some_and(|d| {
                        ["rndis_host", "cdc_ncm", "cdc_ether", "cdc_eem"].contains(&d.as_str())
                    })
            })
            .map(|(_, ip)| ip)
            .collect()
    }
}

#[cfg(not(any(windows, target_os = "linux")))]
mod platform {
    pub fn phones() -> Vec<super::Ipv4Addr> {
        Vec::new()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn recognises_phone_networks() {
        assert!(is_phone_adapter(
            "Remote NDIS based Internet Sharing Device #2"
        ));
        assert!(is_phone_adapter("UsbNcm Host Device"));
        assert!(!is_phone_adapter("Intel(R) Wi-Fi 6E AX211 160MHz"));
        assert!(!is_phone_adapter("Realtek USB GbE Family Controller"));
        let table = "Iface\tDestination\tGateway\tFlags\nusb0\t00000000\t812AA8C0\t0003\nusb0\t002AA8C0\t00000000\t0001\n";
        assert_eq!(
            gateways(table),
            vec![("usb0".into(), Ipv4Addr::new(192, 168, 42, 129))]
        );
        // Must not fail on a machine without a phone attached.
        let _ = phones();
    }
}
