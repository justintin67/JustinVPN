#!/usr/bin/env python3
"""Compile service, resume loader and ViewModel against compile-only platform stubs, NOT an APK build."""
from pathlib import Path
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
DEPS = None
STUBS = {
'Context.kt': '''package android.content
import java.io.File
open class Context {
 companion object { const val MODE_PRIVATE=0; const val NOTIFICATION_SERVICE="notification"; const val BIND_AUTO_CREATE=1 }
 val noBackupFilesDir: File get()=error("stub")
 fun unbindService(connection:ServiceConnection) {}
 fun bindService(i:Intent,c:ServiceConnection,f:Int):Boolean=error("stub")
 val applicationContext: Context get()=error("stub")
 val packageName: String get()=error("stub")
 val filesDir: File get()=error("stub")
 val assets: android.content.res.AssetManager get()=error("stub")
 fun <T> getSystemService(type: Class<T>): T?=error("stub")
 fun getSystemService(name: String): Any=error("stub")
 fun getSharedPreferences(name:String, mode:Int):SharedPreferences=error("stub")
 fun startForegroundService(intent:Intent):Any=error("stub")
 fun startService(intent:Intent):Any=error("stub")
 fun getString(id:Int):String=error("stub")
}
class Intent(context:Context, type:Class<*>) {
 var action:String?=null; var flags:Int=0
 fun putExtra(key:String,value:String):Intent=error("stub")
 fun setAction(action:String):Intent=error("stub")
 fun getStringExtra(key:String):String?=error("stub")
 companion object { const val FLAG_ACTIVITY_SINGLE_TOP=1; const val FLAG_ACTIVITY_CLEAR_TOP=2
 const val ACTION_BOOT_COMPLETED="BOOT"; const val ACTION_MY_PACKAGE_REPLACED="REPLACED" }
}
class ComponentName
interface ServiceConnection {
 fun onServiceConnected(name:ComponentName,binder:android.os.IBinder)
 fun onServiceDisconnected(name:ComponentName)
 fun onBindingDied(name:ComponentName)
 fun onNullBinding(name:ComponentName)
}
abstract class BroadcastReceiver { abstract fun onReceive(context:Context,intent:Intent) }
interface SharedPreferences {
 fun getString(key:String,fallback:String?):String?
 fun getBoolean(key:String,fallback:Boolean):Boolean
 fun getStringSet(key:String,fallback:Set<String>?):Set<String>?
 fun edit():Editor
 interface Editor { fun putString(key:String,value:String?):Editor; fun putBoolean(key:String,value:Boolean):Editor
 fun putStringSet(key:String,value:Set<String>?):Editor; fun apply(); fun commit():Boolean }
}
''',
'Assets.kt': 'package android.content.res\nclass AssetManager { fun open(name:String):java.io.InputStream=error("stub") }',
'Pm.kt': 'package android.content.pm\nclass PackageManager { class NameNotFoundException:Exception() }; object ServiceInfo { const val FOREGROUND_SERVICE_TYPE_SPECIAL_USE=1 }',
'App.kt': '''package android.app
open class Service:android.content.Context() {
 companion object { const val START_STICKY=1; const val START_NOT_STICKY=2; const val STOP_FOREGROUND_REMOVE=1 }
 open fun onCreate() {}; open fun onDestroy() {}; open fun onStartCommand(i:android.content.Intent?,f:Int,id:Int):Int=error("stub")
 fun stopSelf() {}; fun stopSelfResult(id:Int):Boolean=error("stub")
 fun stopForeground(flags:Int) {}; fun startForeground(id:Int,notification:Notification) {}
}
class Notification
class NotificationChannel(id:String,name:String,importance:Int) { var description:String=""; fun setShowBadge(value:Boolean) {} }
class NotificationManager { companion object { const val IMPORTANCE_LOW=1 }; fun createNotificationChannel(c:NotificationChannel) {}; fun notify(id:Int,n:Notification) {}; fun cancel(id:Int) {} }
class PendingIntent { companion object { const val FLAG_IMMUTABLE=1; const val FLAG_UPDATE_CURRENT=2
 fun getActivity(c:android.content.Context,n:Int,i:android.content.Intent,flags:Int):PendingIntent=error("stub")
 fun getService(c:android.content.Context,n:Int,i:android.content.Intent,flags:Int):PendingIntent=error("stub") } }
''',
'Net.kt': '''package android.net
class Network
class NetworkCapabilities {
 companion object { const val TRANSPORT_WIFI=1; const val NET_CAPABILITY_VALIDATED=2; const val NET_CAPABILITY_INTERNET=3; const val NET_CAPABILITY_NOT_VPN=4 }
 fun hasTransport(t:Int):Boolean=error("stub"); fun hasCapability(c:Int):Boolean=error("stub")
}
class NetworkRequest { class Builder { fun addCapability(c:Int)=this; fun build():NetworkRequest=error("stub") } }
class ConnectivityManager {
 val allNetworks:Array<Network> get()=error("stub"); val activeNetwork:Network? get()=error("stub")
 fun getNetworkCapabilities(n:Network):NetworkCapabilities?=error("stub")
 fun getConnectionOwnerUid(protocol:Int,s:java.net.InetSocketAddress,d:java.net.InetSocketAddress):Int=error("stub")
 open class NetworkCallback { open fun onCapabilitiesChanged(n:Network,c:NetworkCapabilities) {}; open fun onLost(n:Network) {} }
 fun registerNetworkCallback(r:NetworkRequest,c:NetworkCallback,h:android.os.Handler) {}
 fun unregisterNetworkCallback(c:NetworkCallback) {}
}
open class VpnService:android.app.Service() {
 companion object { const val SERVICE_INTERFACE="android.net.VpnService"; fun prepare(c:android.content.Context):android.content.Intent?=error("stub") }
 val isAlwaysOn:Boolean get()=error("stub"); val isLockdownEnabled:Boolean get()=error("stub")
 open fun onRevoke() {}
 inner class Builder {
 fun setSession(s:String)=this; fun addAddress(a:String,p:Int)=this; fun addRoute(a:String,p:Int)=this
 fun addDnsServer(a:String)=this; fun setMtu(m:Int)=this; fun addDisallowedApplication(p:String)=this
 fun establish():android.os.ParcelFileDescriptor?=error("stub")
 }
}
''',
'Os.kt': '''package android.os
object Build { object VERSION { const val SDK_INT=36 }; object VERSION_CODES { const val Q=29; const val O=26 } }
object SystemClock { fun elapsedRealtime():Long=error("stub") }
class Looper { companion object { fun getMainLooper():Looper=error("stub") } }
class Handler(looper:Looper, callback:((Message)->Boolean)?=null)
interface IBinder
class Bundle {
 fun getString(k:String):String?=error("stub")
 fun getLong(k:String):Long=error("stub")
 fun putString(k:String,v:String) {}; fun putLong(k:String,v:Long) {}
 fun putBoolean(k:String,v:Boolean) {}; fun putInt(k:String,v:Int) {}
}
class Messenger(channel:Any) { fun send(m:Message) {} }
class Message { var data=Bundle(); var what=0; var replyTo:Messenger?=null
 companion object { fun obtain(h:Handler?, what:Int)=Message() } }
class RemoteException:Exception()
class ParcelFileDescriptor { val fd:Int get()=error("stub"); fun close() {} }
''',
'KeyStore.kt': '''package android.security.keystore
object KeyProperties { const val PURPOSE_AGREE_KEY=64 }
class KeyGenParameterSpec:java.security.spec.AlgorithmParameterSpec {
 class Builder(alias:String, purpose:Int) {
  fun setAlgorithmParameterSpec(spec:java.security.spec.AlgorithmParameterSpec)=this
  fun build()=KeyGenParameterSpec()
 }
}
''',
'System.kt': 'package android.system\nobject Os { fun rename(a:String,b:String) {} }; object OsConstants { const val IPPROTO_TCP=6; const val IPPROTO_UDP=17 }',
'Util.kt': '''package android.util
object Log { fun i(t:String,m:String)=0; fun d(t:String,m:String)=0; fun w(t:String,m:String)=0; fun e(t:String,m:String)=0 }
class LruCache<K:Any,V>(n:Int) { fun evictAll():Unit=error("stub"); fun snapshot():Map<K,V> = error("stub"); fun put(k:K,v:V):V?=error("stub"); fun remove(k:K):V?=error("stub") }
''',
'CoreCompat.kt': '''package androidx.core.app
object ServiceCompat { const val STOP_FOREGROUND_REMOVE=1
fun startForeground(s:android.app.Service,id:Int,n:android.app.Notification,t:Int) {}; fun stopForeground(s:android.app.Service,f:Int) {} }
object NotificationCompat { const val PRIORITY_LOW=1; const val VISIBILITY_PRIVATE=0
 class Builder(c:android.content.Context,id:String) {
 fun setVisibility(v:Int)=this; fun setPublicVersion(n:android.app.Notification)=this
 fun setContentTitle(s:String)=this; fun setContentText(s:String)=this; fun setSmallIcon(i:Int)=this
 fun addAction(icon:Int,label:CharSequence,action:android.app.PendingIntent)=this
 fun setContentIntent(i:android.app.PendingIntent)=this; fun setOngoing(b:Boolean)=this; fun setPriority(i:Int)=this
 fun build():android.app.Notification=error("stub")
 } }
''',
'AndroidR.kt': 'package android\nobject R { object drawable { const val ic_lock_lock=1; const val ic_menu_close_clear_cancel=2 } }',
'Build.kt': 'package com.example\nclass MainActivity\nobject BuildConfig { const val JUSTIN_ACCOUNT_API=""; const val JUSTIN_CATALOG_SIGNER="" }; object R { object string { const val jv_sub_untitled=1 } }',
'Seq.kt': 'package go\nobject Seq { fun setContext(c:Any) {} }',
'Native.kt': '''package libv2ray
interface ProcessFinder { fun findProcessByConnection(n:String,s:String,sp:Long,d:String,dp:Long):Long }
object Libv2ray { fun initCoreEnv(a:String,b:String) {}; fun newCoreController(c:Any):CoreController=error("stub") }
class CoreController { fun getIsRunning():Boolean=error("stub"); fun startLoop(c:String,fd:Int) {}; fun startLoop(c:String,fd:Long) {}
fun stopLoop() {}; fun registerProcessFinder(f:ProcessFinder) {} }
''',
'Compose.kt': '''package androidx.compose.runtime
class MutableLongState(var longValue:Long)
fun mutableLongStateOf(v:Long)=MutableLongState(v)
operator fun MutableLongState.getValue(t:Any?,p:kotlin.reflect.KProperty<*>):Long=longValue
operator fun MutableLongState.setValue(t:Any?,p:kotlin.reflect.KProperty<*>,v:Long) { longValue=v }
''',
'Lifecycle.kt': 'package androidx.lifecycle\nopen class ViewModel\nval ViewModel.viewModelScope:kotlinx.coroutines.CoroutineScope get()=error("stub")',
'AppDeps.kt': '''package com.example.vpn
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
class CoreCallbackHandler(val onStartup:()->Unit={},val onShutdown:()->Unit={},val onStatusChange:(Long)->Unit={})
class EncryptedSubscriptionFile(c:Context,n:String,k:String,l:Int) { fun read():ByteArray?=error("stub"); fun write(b:ByteArray) {}; fun delete() {} }
class ImportedSubscriptionStore(c:Context) { fun load():List<ImportedSubscription> = error("stub") }
data class AddressCatalogEntry(val nodeId:String,val address:String,val revision:Long,val expiresAt:Long,val signerId:String,val sourceId:String) {
 fun forProfile(d:String,p:VlessRealityProfile,t:Long):VlessRealityProfile?=error("stub") }
object AddressCatalog { fun publicKeyPem(p:java.security.interfaces.ECPublicKey):String=error("stub")
const val MAX_FILE_BYTES=100; fun supports(p:VlessRealityProfile)=true; fun readSigner(s:String):java.security.PublicKey=error("stub")
fun open(p:String,privateKey:java.security.PrivateKey,publicKey:java.security.interfaces.ECPublicKey,signer:java.security.PublicKey,device:String,node:String,previous:AddressCatalogEntry?,now:Long,provider:java.security.Provider?,allowEqualRevision:Boolean):AddressCatalogEntry=error("stub") }
data class ImportedSubscriptionsState(val items:List<ImportedSubscription> = emptyList(),val ready:Boolean=false)
class ImportedSubscriptions(s:kotlinx.coroutines.CoroutineScope) { val state=MutableStateFlow(ImportedSubscriptionsState()); fun initialize(c:Context) {}; fun clearError() {}
fun add(c:Context,i:String,n:String,d:()->Unit) {}; fun refresh(c:Context,id:String) {}; fun edit(c:Context,id:String,n:String,i:String,d:()->Unit) {}
fun setPinned(c:Context,id:String,p:Boolean) {}; fun remove(c:Context,id:String,d:()->Unit) {} }
object ManagedSubscriptionStore { fun validatedUrl(s:String):String=error("stub") }
object LatencyProbeService {
 const val MEASURE=1; const val CANCEL=2; const val RESULT=3; const val NO_RESPONSE=-1L; const val BUSY=-2L
 const val REQUEST_ID="request"; const val PROFILE="profile"; const val DEADLINE="deadline"; const val LATENCY="latency"
 const val SCAN_ID="scan"; const val INDEX="index"; const val IMPORTED="imported"
}
''',
}


def main():
    import argparse
    global ROOT, DEPS
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=ROOT)
    parser.add_argument('--deps', required=True, type=Path)
    args=parser.parse_args()
    ROOT=args.root.resolve(); DEPS=args.deps.resolve()
    cp = os.pathsep.join(str(p) for p in sorted(DEPS.glob('*.jar')))
    names = '''VlessRealityProfile VlessRealityProfileJson VlessUriParser VlessEncryption VlessProfileValidator VmessUriParser ImportedTlsSettings
    BoundedProfileJson XhttpTuning GrantRetentionPolicy ManagedFeedAuthority ManagedLocation SubscriptionRepository SubscriptionParser SubscriptionParseResult SubscriptionRefreshPolicy SubscriptionClient ConnectionSources
    SmartConnectProfileKey SmartConnectProfileOrder SmartConnectAttemptQueue SmartConnectFailureHistory SmartConnectAdaptiveHistory SmartConnectAttemptOutcome
    CustomDomainRules XrayConfigBuilder JustinRuRoutingDomains XrayConnectivityProbe SafeDiagnostics GeoDataIntegrity RoutingProfilesSettings
    CustomDomainRoutingSettings RuRoutingSettings SplitTunnelingSettings ConnectionLatency PublicEndpoint PublicSubscriptionClient ImportedSubscriptionLoader ManualVlessInput
    JustinAccount JustinAccess AccountStatusDetails DeviceTrialHistory ConnectionPolicy VpnRuntimePolicy VpnRuntimeSettings VpnResumeSelection DnsWire TunnelDiagnostics VpnResumeStore GuidedMode VpnBootReceiver SimpleVpnService LatencyProbeClient AddressCatalogDevice SupportMail'''.split()
    sources = [ROOT/'app/src/main/java/com/example/vpn'/f'{name}.kt' for name in names]
    sources += [ROOT/'app/src/main/java/com/example'/p for p in (
        'ui/viewmodel/VpnViewModel.kt', 'data/model/VpnModels.kt', 'data/repository/VpnRepository.kt')]
    import re
    STUBS['AppDeps.kt'] = re.sub(r'(?m)^(class|object|data class) ', r'internal \1 ', STUBS['AppDeps.kt'])
    with tempfile.TemporaryDirectory(prefix='justin-compile-only-') as folder:
        work=Path(folder)
        for name, source in STUBS.items():
            path=work/name
            path.write_text(source)
            sources.append(path)
        subprocess.run(['java','-Xmx1g','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
            '-no-stdlib','-no-reflect','-nowarn','-classpath',cp,'-jvm-target','21','-d',str(work/'runtime.jar')]
            + list(map(str,sources)),check=True,cwd=ROOT)
        print('SERVICE_ACCOUNT_RESUME_VIEWMODEL_COMPILE_ONLY_OK; NOT_ANDROID_SDK_OR_APK')


if __name__=='__main__':
    main()
