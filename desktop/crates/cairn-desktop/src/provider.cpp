// Native Windows WebAuthn plug-in. The OS loads this server only via packaged COM.
// Resolve the optional API at runtime so QR and encrypted transfers work on older PCs.
#include <windows.h>
#include <appmodel.h>
#include <objbase.h>
#include <webauthn.h>
#include <webauthnplugin.h>
#include <pluginauthenticator.h>
#include <bcrypt.h>
#include <ncrypt.h>
#include <atomic>
#include <mutex>
#include <new>

namespace {
constexpr GUID clsid{0x12572e11,0x09c2,0x48a4,{0x92,0x5f,0x36,0x80,0xaf,0xe3,0x80,0xd1}};
constexpr auto logo=L"PHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCA2NCA2NCI+PHJlY3Qgd2lkdGg9IjY0IiBoZWlnaHQ9IjY0IiByeD0iMTYiIGZpbGw9IiMyMTViNDIiLz48cGF0aCBkPSJNMTIgNDloNDBNMTggMzVoMjhNMjYgMjFoMTIiIHN0cm9rZT0iI2ZmZiIgc3Ryb2tlLXdpZHRoPSIxMCIgc3Ryb2tlLWxpbmVjYXA9InJvdW5kIi8+PC9zdmc+";
HMODULE api() {
    static HMODULE dll=LoadLibraryExW(L"webauthn.dll",nullptr,LOAD_LIBRARY_SEARCH_SYSTEM32);
    return dll;
}
#define API(fn) reinterpret_cast<decltype(&fn)>(api() ? GetProcAddress(api(),#fn) : nullptr)
bool supported() {
    UINT32 n=0;
    return GetCurrentPackageFullName(&n,nullptr)==ERROR_INSUFFICIENT_BUFFER &&
        API(WebAuthNPluginGetOperationSigningPublicKey) && API(WebAuthNPluginFreePublicKeyResponse) &&
        API(WebAuthNPluginAddAuthenticator) && API(WebAuthNPluginGetAuthenticatorState) &&
        API(WebAuthNPluginFreeAddAuthenticatorResponse);
}
bool verified(PCWEBAUTHN_PLUGIN_OPERATION_REQUEST r) {
    if (!supported() || !r || r->requestType!=WEBAUTHN_PLUGIN_REQUEST_TYPE_CTAP2_CBOR ||
        !r->pbRequestSignature || !r->cbRequestSignature || r->cbRequestSignature>1024 ||
        !r->pbEncodedRequest || !r->cbEncodedRequest || r->cbEncodedRequest>131072) return false;
    AUTHENTICATOR_STATE state{};
    if (FAILED(API(WebAuthNPluginGetAuthenticatorState)(clsid,&state)) || state!=AuthenticatorState_Enabled) return false;
    DWORD size=0;
    BYTE* bytes=nullptr;
    if (FAILED(API(WebAuthNPluginGetOperationSigningPublicKey)(clsid,&size,&bytes)) || !bytes) return false;
    bool valid=false;
    NCRYPT_PROV_HANDLE provider{};
    NCRYPT_KEY_HANDLE pub{};
    BYTE digest[32]{};
    if (size>=sizeof(BCRYPT_KEY_BLOB) &&
        BCryptHash(BCRYPT_SHA256_ALG_HANDLE,nullptr,0,r->pbEncodedRequest,r->cbEncodedRequest,digest,32)==0 &&
        NCryptOpenStorageProvider(&provider,MS_KEY_STORAGE_PROVIDER,0)==0 &&
        NCryptImportKey(provider,0,BCRYPT_PUBLIC_KEY_BLOB,nullptr,&pub,bytes,size,0)==0) {
        bool rsa=reinterpret_cast<BCRYPT_KEY_BLOB*>(bytes)->Magic==BCRYPT_RSAPUBLIC_MAGIC;
        BCRYPT_PSS_PADDING_INFO padding{BCRYPT_SHA256_ALGORITHM,32};
        valid=NCryptVerifySignature(pub,rsa?&padding:nullptr,digest,32,r->pbRequestSignature,
            r->cbRequestSignature,rsa?BCRYPT_PAD_PSS:0)==0;
    }
    if (pub) NCryptFreeObject(pub);
    if (provider) NCryptFreeObject(provider);
    API(WebAuthNPluginFreePublicKeyResponse)(bytes);
    return valid;
}

using Handler=DWORD (*)(int,const BYTE*,DWORD,BYTE*);
Handler handle=nullptr;
std::atomic<bool> started{},cancelled{},done{};
std::mutex transaction;
GUID current{};
HRESULT operation(int make,PCWEBAUTHN_PLUGIN_OPERATION_REQUEST req,PWEBAUTHN_PLUGIN_OPERATION_RESPONSE reply) {
    if (!reply) return E_INVALIDARG;
    *reply={};
    if (!verified(req)) return E_ACCESSDENIED;
    {
        std::lock_guard guard(transaction);
        if (started.exchange(true)) return HRESULT_FROM_WIN32(ERROR_BUSY);
        current=req->transactionId;
    }
    BYTE response[4096]{};
    DWORD n=handle(make,req->pbEncodedRequest,req->cbEncodedRequest,response);
    std::lock_guard guard(transaction);
    done=true;
    if (!n || n>sizeof(response) || cancelled) return NTE_USER_CANCELLED;
    auto out=static_cast<BYTE*>(CoTaskMemAlloc(n));
    if (!out) return E_OUTOFMEMORY;
    memcpy(out,response,n);
    reply->cbEncodedResponse=n;
    reply->pbEncodedResponse=out;
    return S_OK;
}
class Provider final: public IPluginAuthenticator {
    std::atomic<ULONG> count{1};
public:
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID id,void** out) override {
        if (!out) return E_POINTER;
        *out=nullptr;
        if (id!=IID_IUnknown && id!=__uuidof(IPluginAuthenticator)) return E_NOINTERFACE;
        *out=static_cast<IPluginAuthenticator*>(this);AddRef();return S_OK;
    }
    ULONG STDMETHODCALLTYPE AddRef() override {return ++count;}
    ULONG STDMETHODCALLTYPE Release() override {ULONG n=--count;if (!n) delete this;return n;}
    HRESULT STDMETHODCALLTYPE GetLockStatus(PLUGIN_LOCK_STATUS* status) override {
        if (!status) return E_POINTER;
        *status=PluginLocked;return S_OK;
    }
    HRESULT STDMETHODCALLTYPE MakeCredential(PCWEBAUTHN_PLUGIN_OPERATION_REQUEST r,PWEBAUTHN_PLUGIN_OPERATION_RESPONSE out) override {
        return operation(1,r,out);
    }
    HRESULT STDMETHODCALLTYPE GetAssertion(PCWEBAUTHN_PLUGIN_OPERATION_REQUEST r,PWEBAUTHN_PLUGIN_OPERATION_RESPONSE out) override {
        return operation(0,r,out);
    }
    HRESULT STDMETHODCALLTYPE CancelOperation(PCWEBAUTHN_PLUGIN_CANCEL_OPERATION_REQUEST r) override {
        std::lock_guard guard(transaction);
        if (!started || done || !r || r->transactionId!=current) return NTE_NOT_FOUND;
        cancelled=true;return S_OK;
    }
};
class Factory final:public IClassFactory {
public:
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID id,void** out) override {
        if (!out) return E_POINTER;
        *out=nullptr;
        if (id!=IID_IUnknown && id!=IID_IClassFactory) return E_NOINTERFACE;
        *out=static_cast<IClassFactory*>(this);AddRef();return S_OK;
    }
    ULONG STDMETHODCALLTYPE AddRef() override {return 2;}
    ULONG STDMETHODCALLTYPE Release() override {return 1;}
    HRESULT STDMETHODCALLTYPE LockServer(BOOL) override {return S_OK;}
    HRESULT STDMETHODCALLTYPE CreateInstance(IUnknown* outer,REFIID id,void** out) override {
        if (outer) return CLASS_E_NOAGGREGATION;
        auto p=new(std::nothrow) Provider;
        if (!p) return E_OUTOFMEMORY;
        HRESULT hr=p->QueryInterface(id,out);
        p->Release();return hr;
    }
};
}

// SDK compatibility probe for the test suite. No account or registration needed.
extern "C" int cairn_decode(int make,const BYTE* bytes,DWORD n) {
    if (!API(WebAuthNDecodeMakeCredentialRequest) || !API(WebAuthNDecodeGetAssertionRequest) ||
        !API(WebAuthNFreeDecodedMakeCredentialRequest) || !API(WebAuthNFreeDecodedGetAssertionRequest)) return -1;
    if (make) {
        PWEBAUTHN_CTAPCBOR_MAKE_CREDENTIAL_REQUEST r=nullptr;
        if (FAILED(API(WebAuthNDecodeMakeCredentialRequest)(n,bytes,&r)) || !r) return 0;
        bool valid=r->cbClientDataHash==32 && r->pRpInformation && r->pUserInformation;
        API(WebAuthNFreeDecodedMakeCredentialRequest)(r);
        return valid;
    }
    PWEBAUTHN_CTAPCBOR_GET_ASSERTION_REQUEST r=nullptr;
    if (FAILED(API(WebAuthNDecodeGetAssertionRequest)(n,bytes,&r)) || !r) return 0;
    bool valid=r->cbClientDataHash==32 && r->pwszRpId;
    API(WebAuthNFreeDecodedGetAssertionRequest)(r);
    return valid;
}
extern "C" int cairn_state() {
    if (!supported()) return -1;
    AUTHENTICATOR_STATE state{};
    if (FAILED(API(WebAuthNPluginGetAuthenticatorState)(clsid,&state))) return 0;
    return state==AuthenticatorState_Enabled?2:1;
}
extern "C" int cairn_register(const BYTE* info,DWORD n) {
    if (!supported() || !info || !n) return 0;
    WEBAUTHN_PLUGIN_ADD_AUTHENTICATOR_OPTIONS opts{L"Cairn",clsid,L"app.cairn.notes",logo,logo,n,info,0,nullptr};
    PWEBAUTHN_PLUGIN_ADD_AUTHENTICATOR_RESPONSE result=nullptr;
    HRESULT hr=API(WebAuthNPluginAddAuthenticator)(&opts,&result);
    if (result) API(WebAuthNPluginFreeAddAuthenticatorResponse)(result);
    return SUCCEEDED(hr);
}
extern "C" int cairn_cancelled() {return cancelled?1:0;}
extern "C" void cairn_serve(Handler callback) {
    if (!supported() || FAILED(CoInitializeEx(nullptr,COINIT_MULTITHREADED))) return;
    static Factory factory;
    DWORD cookie{};
    handle=callback;
    if (SUCCEEDED(CoRegisterClassObject(clsid,&factory,CLSCTX_LOCAL_SERVER,REGCLS_MULTIPLEUSE,&cookie))) {
        auto begin=GetTickCount64();
        while (!done && GetTickCount64()-begin<(started?160000ULL:25000ULL)) Sleep(40);
        cancelled=true;
        Sleep(400);
        CoRevokeClassObject(cookie);
    }
    CoUninitialize();
}
