//! RFCOMM carries the existing Noise-encrypted stream, never a second vault or identity.
use std::io;
use std::net::{TcpListener, TcpStream};
use std::sync::{
    Arc,
    atomic::{AtomicBool, Ordering},
};
use std::time::Duration;

pub const SYNC: u128 = 0x1976f4e9_6f7b_489a_9a9d_63bdac5a0001;
pub const SETUP: u128 = 0x1976f4e9_6f7b_489a_9a9d_63bdac5a0002;
#[derive(Clone)]
pub struct Device {
    pub name: String,
    pub address: String,
}

/// The bridge only copies ciphertext. Noise authenticates the remote Cairn key at either end.
fn bridge(a: TcpStream, b: TcpStream) -> io::Result<()> {
    let mut ar = a.try_clone()?;
    let mut bw = b.try_clone()?;
    std::thread::spawn(move || {
        let _ = io::copy(&mut ar, &mut bw);
        let _ = ar.shutdown(std::net::Shutdown::Both);
        let _ = bw.shutdown(std::net::Shutdown::Both);
    });
    std::thread::spawn(move || {
        let (mut a, mut b) = (a, b);
        let _ = io::copy(&mut b, &mut a);
        let _ = a.shutdown(std::net::Shutdown::Both);
        let _ = b.shutdown(std::net::Shutdown::Both);
    });
    Ok(())
}

pub fn connect(address: &str, service: u128) -> io::Result<TcpStream> {
    let bt = platform::connect(address, service)?;
    // Keeping TCP internally avoids changing the byte-compatible channel framing.
    let listener = TcpListener::bind("127.0.0.1:0")?;
    let client = TcpStream::connect(listener.local_addr()?)?;
    let (local, _) = listener.accept()?;
    bridge(local, bt)?;
    Ok(client)
}

pub fn devices() -> io::Result<Vec<Device>> {
    platform::devices()
}
pub fn supported() -> bool {
    cfg!(windows)
}

pub fn listen(service: u128, port: u16, stop: Arc<AtomicBool>) -> io::Result<()> {
    platform::listen(service, port, stop)
}

#[cfg(not(windows))]
mod platform {
    use super::*;
    fn unavailable<T>() -> io::Result<T> {
        Err(io::Error::other(
            "Bluetooth is currently available on Windows and Android. Use Wi-Fi on this computer.",
        ))
    }
    pub fn connect(_: &str, _: u128) -> io::Result<TcpStream> {
        unavailable()
    }
    pub fn devices() -> io::Result<Vec<Device>> {
        unavailable()
    }
    pub fn listen(_: u128, _: u16, _: Arc<AtomicBool>) -> io::Result<()> {
        unavailable()
    }
}

#[cfg(windows)]
mod platform {
    use super::*;
    use std::mem::{size_of, zeroed};
    use std::os::windows::io::FromRawSocket;
    use windows_sys::Win32::Devices::Bluetooth::*;
    use windows_sys::Win32::Networking::WinSock as w;
    use windows_sys::core::GUID;

    fn err() -> io::Error {
        io::Error::from_raw_os_error(unsafe { w::WSAGetLastError() })
    }
    fn init() -> io::Result<()> {
        // std's TCP initialization is process-wide; WSAStartup is idempotent but needs balancing.
        let listener = TcpListener::bind("127.0.0.1:0")?;
        drop(listener);
        Ok(())
    }
    fn socket() -> io::Result<TcpStream> {
        init()?;
        let raw = unsafe { w::socket(AF_BTH as i32, w::SOCK_STREAM, BTHPROTO_RFCOMM as i32) };
        if raw == w::INVALID_SOCKET {
            return Err(err());
        }
        Ok(unsafe { TcpStream::from_raw_socket(raw as _) })
    }
    fn mac(n: u64) -> String {
        (0..6)
            .rev()
            .map(|i| format!("{:02X}", (n >> (i * 8)) & 255))
            .collect::<Vec<_>>()
            .join(":")
    }
    pub fn devices() -> io::Result<Vec<Device>> {
        let mut params: BLUETOOTH_DEVICE_SEARCH_PARAMS = unsafe { zeroed() };
        params.dwSize = size_of::<BLUETOOTH_DEVICE_SEARCH_PARAMS>() as u32;
        params.fReturnAuthenticated = 1;
        params.fReturnRemembered = 1;
        let mut info: BLUETOOTH_DEVICE_INFO = unsafe { zeroed() };
        info.dwSize = size_of::<BLUETOOTH_DEVICE_INFO>() as u32;
        let find = unsafe { BluetoothFindFirstDevice(&params, &mut info) };
        if find.is_null() {
            return Ok(Vec::new());
        }
        let mut out = Vec::new();
        loop {
            let end = info
                .szName
                .iter()
                .position(|c| *c == 0)
                .unwrap_or(info.szName.len());
            out.push(Device {
                name: String::from_utf16_lossy(&info.szName[..end]),
                address: mac(unsafe { info.Address.Anonymous.ullLong }),
            });
            if out.len() >= 64 || unsafe { BluetoothFindNextDevice(find, &mut info) } == 0 {
                break;
            }
        }
        unsafe {
            BluetoothFindDeviceClose(find);
        }
        Ok(out)
    }
    pub fn connect(address: &str, service: u128) -> io::Result<TcpStream> {
        use std::os::windows::io::AsRawSocket;
        let n = u64::from_str_radix(&address.replace(':', ""), 16)
            .map_err(|_| io::Error::other("Invalid Bluetooth address"))?;
        let stream = socket()?;
        let addr = SOCKADDR_BTH {
            addressFamily: AF_BTH,
            btAddr: n,
            serviceClassId: GUID::from_u128(service),
            port: 0,
        };
        let raw = stream.as_raw_socket() as w::SOCKET;
        let mut mode = 1;
        if unsafe { w::ioctlsocket(raw, w::FIONBIO, &mut mode) } == w::SOCKET_ERROR {
            return Err(err());
        }
        let result = unsafe {
            w::connect(
                stream.as_raw_socket() as _,
                &addr as *const _ as _,
                size_of::<SOCKADDR_BTH>() as i32,
            )
        };
        if result == w::SOCKET_ERROR {
            let code = unsafe { w::WSAGetLastError() };
            if code != w::WSAEWOULDBLOCK && code != w::WSAEINPROGRESS {
                return Err(io::Error::from_raw_os_error(code));
            }
            let mut write: w::FD_SET = unsafe { zeroed() };
            write.fd_count = 1;
            write.fd_array[0] = raw;
            let mut except = write;
            let timeout = w::TIMEVAL {
                tv_sec: 12,
                tv_usec: 0,
            };
            if unsafe { w::select(0, std::ptr::null_mut(), &mut write, &mut except, &timeout) } <= 0
            {
                return Err(io::Error::new(
                    io::ErrorKind::TimedOut,
                    "Bluetooth device did not respond",
                ));
            }
            let mut error = 0i32;
            let mut len = size_of::<i32>() as i32;
            if unsafe {
                w::getsockopt(
                    raw,
                    w::SOL_SOCKET,
                    w::SO_ERROR,
                    &mut error as *mut _ as _,
                    &mut len,
                )
            } == w::SOCKET_ERROR
            {
                return Err(err());
            }
            if error != 0 {
                return Err(io::Error::from_raw_os_error(error));
            }
        }
        mode = 0;
        if unsafe { w::ioctlsocket(raw, w::FIONBIO, &mut mode) } == w::SOCKET_ERROR {
            return Err(err());
        }
        Ok(stream)
    }
    pub fn listen(service: u128, port: u16, stop: Arc<AtomicBool>) -> io::Result<()> {
        use std::os::windows::io::AsRawSocket;
        let stream = socket()?;
        let raw = stream.as_raw_socket() as w::SOCKET;
        let mut addr = SOCKADDR_BTH {
            addressFamily: AF_BTH,
            btAddr: 0,
            serviceClassId: GUID::from_u128(0),
            port: u32::MAX,
        };
        if unsafe { w::bind(raw, &addr as *const _ as _, size_of::<SOCKADDR_BTH>() as _) }
            == w::SOCKET_ERROR
        {
            return Err(err());
        }
        let mut len = size_of::<SOCKADDR_BTH>() as i32;
        if unsafe { w::getsockname(raw, &mut addr as *mut _ as _, &mut len) } == w::SOCKET_ERROR {
            return Err(err());
        }
        if unsafe { w::listen(raw, 4) } == w::SOCKET_ERROR {
            return Err(err());
        }
        let mut guid = GUID::from_u128(service);
        let mut name: Vec<u16> = "Cairn encrypted sync\0".encode_utf16().collect();
        let mut cs: w::CSADDR_INFO = unsafe { zeroed() };
        cs.LocalAddr.lpSockaddr = &mut addr as *mut _ as _;
        cs.LocalAddr.iSockaddrLength = len;
        cs.iSocketType = w::SOCK_STREAM;
        cs.iProtocol = BTHPROTO_RFCOMM as i32;
        let mut query: w::WSAQUERYSETW = unsafe { zeroed() };
        query.dwSize = size_of::<w::WSAQUERYSETW>() as u32;
        query.lpszServiceInstanceName = name.as_mut_ptr();
        query.lpServiceClassId = &mut guid;
        query.dwNameSpace = NS_BTH;
        query.dwNumberOfCsAddrs = 1;
        query.lpcsaBuffer = &mut cs;
        if unsafe { w::WSASetServiceW(&query, w::RNRSERVICE_REGISTER, 0) } == w::SOCKET_ERROR {
            return Err(err());
        }
        let mut nonblocking = 1;
        unsafe {
            w::ioctlsocket(raw, w::FIONBIO, &mut nonblocking);
        }
        while !stop.load(Ordering::Relaxed) {
            let accepted = unsafe { w::accept(raw, std::ptr::null_mut(), std::ptr::null_mut()) };
            if accepted != w::INVALID_SOCKET {
                let mut blocking = 0;
                unsafe {
                    w::ioctlsocket(accepted, w::FIONBIO, &mut blocking);
                }
                let bt = unsafe { TcpStream::from_raw_socket(accepted as _) };
                if let Ok(local) = TcpStream::connect(("127.0.0.1", port)) {
                    let _ = bridge(bt, local);
                }
            } else {
                std::thread::sleep(Duration::from_millis(100));
            }
        }
        unsafe {
            w::WSASetServiceW(&query, w::RNRSERVICE_DELETE, 0);
        }
        Ok(())
    }
}
