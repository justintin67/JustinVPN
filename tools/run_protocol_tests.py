#!/usr/bin/env python3
"""Run the platform-independent protocol suite with a local Kotlin/JUnit classpath.

No Android SDK, APK build or native core execution is performed. Compile-only
platform stubs throw if called; routing codecs and the injected latency scan use
their real source. The native measure path is not exercised.
"""
import argparse
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import tempfile


def synthetic_contract(root):
    if not (root / "server/cdn/test_render.py").is_file():
        return None  # The public client intentionally excludes the server renderer.
    spec = importlib.util.spec_from_file_location('cdn_fixture', root / 'server/cdn/test_render.py')
    fixtures = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(fixtures)
    contract = []
    for preset in fixtures.module.PRESETS:
        output = fixtures.module.render(fixtures.fixture(preset))
        contract.append({'uri': output['subscription.txt'].strip(),
                         'client': json.loads(output['client.xray.json']),
                         'origin': json.loads(output['origin.xray.json'])})
    return contract


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--deps', action='append', type=Path,
                        help='directory containing Kotlin 2.2.10, JUnit 4.13.2, JSON, coroutines, OkHttp and Okio jars')
    parser.add_argument('--write-contract', type=Path, help='create only the synthetic CDN contract for Gradle')
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    if args.write_contract:
        with args.write_contract.open('x', encoding='utf-8') as output:
            contract = synthetic_contract(root)
            if contract is None:
                raise SystemExit("Synthetic server contract unavailable in public source")
            json.dump(contract, output)
        return
    if not args.deps:
        parser.error('--deps is required to run tests')
    src = root / 'app/src/main/java/com/example/vpn'
    tests = root / 'app/src/test/java/com/example/vpn'
    names = '''SupportMail VlessRealityProfile VlessRealityProfileJson VlessUriParser VlessEncryption
        VlessProfileValidator VmessUriParser ImportedTlsSettings BoundedProfileJson XhttpTuning
        GrantRetentionPolicy ManagedFeedAuthority ManagedLocation SubscriptionRepository SubscriptionParser SubscriptionParseResult SubscriptionRefreshPolicy SubscriptionClient
        ConnectionSources SmartConnectProfileKey SmartConnectProfileOrder SmartConnectAttemptQueue
        SmartConnectFailureHistory SmartConnectAdaptiveHistory SmartConnectAttemptOutcome
        CustomDomainRules XrayConfigBuilder JustinRuRoutingDomains XrayConnectivityProbe SafeDiagnostics GeoDataIntegrity
        RoutingProfilesSettings CustomDomainRoutingSettings RuRoutingSettings SplitTunnelingSettings
        ConnectionLatency PublicEndpoint PublicSubscriptionClient ImportedSubscriptionLoader ManualVlessInput
        JustinAccess DeviceTrialHistory AccountStatusDetails GuidedMode ConnectionPolicy VpnRuntimePolicy VpnRuntimeSettings VpnResumeSelection DnsWire TunnelDiagnostics'''.split()
    classes = '''Candidate1014Test SupportMailTest VlessUriParserTest SubscriptionParserTest SubscriptionPipelineTest
        XrayConfigBuilderTest VlessRealityProfileJsonTest SubscriptionRefreshSafetyTest
        SubscriptionClientTest SmartConnectProfileOrderTest SmartConnectAttemptQueueTest
        SmartConnectSelectionHistoryTest SmartConnectAdaptiveHistoryTest CustomDomainRulesTest
        CustomDomainRoutingConfigTest SafeDiagnosticsTest XrayConnectivityProbeTest
        GeoDataIntegrityTest CdnProtocolIntegrationTest ImportedConnectionsTest SubscriptionImportRegressionTest
        MadridSelectionTest ManagedLocationTest HomeSelectionTest ConnectionPolicyTest GrantRetentionPolicyTest ManagedSubscriptionHttpTest JustinAccessContinuityTest Audit109Test DeviceTrialHistoryTest AccountStatusDetailsTest GuidedModeTest JustinRuRoutingTest GlobalRoutingRulesTest VpnRuntimePolicyTest TunnelDiagnosticsTest'''.split()
    cp = os.pathsep.join(str(p) for folder in args.deps for p in sorted(folder.resolve().glob('*.jar')))
    files = [src / (name + '.kt') for name in names] + [tests / (name + '.kt') for name in classes]
    with tempfile.TemporaryDirectory(prefix='justin-protocol-tests-') as folder:
        work = Path(folder)
        stubs = {
            'Context.kt': '''package android.content
open class Context {
    companion object { const val MODE_PRIVATE = 0 }
    val applicationContext: Context get() = throw AssertionError("Android path is excluded")
    fun getSharedPreferences(name: String, mode: Int): SharedPreferences = throw AssertionError("Android path is excluded")
}
interface SharedPreferences {
    fun getString(key: String, fallback: String?): String?
    fun getBoolean(key: String, fallback: Boolean): Boolean
    fun getStringSet(key: String, fallback: Set<String>?): Set<String>?
    fun edit(): Editor
    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun putBoolean(key: String, value: Boolean): Editor
        fun putStringSet(key: String, value: Set<String>?): Editor
        fun apply()
        fun commit(): Boolean
    }
}
''',
            'Clock.kt': 'package android.os\nobject SystemClock { fun elapsedRealtime(): Long = throw AssertionError("Android path is excluded") }',
            'Log.kt': 'package android.util\nobject Log { fun i(tag: String, message: String): Int = throw AssertionError("Android path is excluded") }',
            'Seq.kt': 'package go\nobject Seq { fun setContext(context: Any): Unit = throw AssertionError("Native path is excluded") }',
            'Callback.kt': 'package com.example.vpn\nclass CoreCallbackHandler',
            'Core.kt': '''package libv2ray
object Libv2ray {
    fun initCoreEnv(a: String, b: String): Unit = throw AssertionError("Native path is excluded")
    fun newCoreController(callback: Any): CoreController = throw AssertionError("Native path is excluded")
}
class CoreController {
    fun startLoop(config: String, descriptor: Long): Unit = throw AssertionError("Native path is excluded")
    fun stopLoop(): Unit = throw AssertionError("Native path is excluded")
}
'''
        }
        stub_paths = []
        for name, content in stubs.items():
            stub = work / name
            stub.write_text(content)
            stub_paths.append(stub)
        contract = synthetic_contract(root)
        contract_path = work / 'contract.json'
        if contract is not None:
            contract_path.write_text(json.dumps(contract))
        components = ['LiquidGlassLens', 'LiquidTouchField']
        files += [src.parent / 'data/model/VpnModels.kt']
        files += [src.parent / 'ui/components' / (name + '.kt') for name in components]
        files += [tests.parent / 'ui/components' / (name + 'Test.kt') for name in components]
        known = set(classes) | {c + 'Test' for c in components}
        excluded = {'RealSubscriptionPipelineTest','RealSubscriptionDiagnosticsTest','AddressCatalogTest'}
        missing = {f.stem for f in tests.parent.rglob('*Test.kt')} - known - excluded
        if missing:
            raise SystemExit('Add new offline suites: ' + ','.join(sorted(missing)))
        print('Portable runner excludes only: ' + ', '.join(sorted(excluded)))
        jar = work / 'protocol-tests.jar'
        commands = [
            ['java', '-Xmx1g', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
             '-no-stdlib', '-no-reflect', '-classpath', cp, '-jvm-target', '21', '-d', str(jar)]
            + list(map(str, files + stub_paths)),
            ['java', '-ea'] + (['-Djustin.cdn.contract=' + str(contract_path)] if contract is not None else []) + [
             '-Djustin.routing.profile=' + str(root / 'routing/Justin-RU-Routing.happ.json'),
             '-cp', str(jar) + os.pathsep + cp, 'org.junit.runner.JUnitCore']
            + ['com.example.vpn.' + name for name in classes]
            + ['com.example.ui.components.' + c + 'Test' for c in components]
        ]
        for command in commands:
            subprocess.run(command, cwd=root, check=True)


if __name__ == '__main__':
    main()
