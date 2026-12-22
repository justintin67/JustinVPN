#!/usr/bin/env python3
"""Parse Kotlin sources using the real compiler's PSI. No Android/Compose type check is claimed."""
import os
from pathlib import Path
import subprocess
import tempfile

ROOT=Path(__file__).resolve().parents[1]
DEPS=None
SOURCE='''import java.io.File
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.com.intellij.psi.PsiErrorElement
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.psi.KtPsiFactory
fun main(args:Array<String>) {
 val disposable=Disposer.newDisposable()
 try {
  val env=KotlinCoreEnvironment.createForProduction(disposable,CompilerConfiguration(),EnvironmentConfigFiles.JVM_CONFIG_FILES)
  val factory=KtPsiFactory(env.project,false)
  var count=0
  File(args[0]).walkTopDown().filter { it.isFile && it.extension=="kt" }.forEach { file ->
   val parsed=factory.createFile(file.name,file.readText().removePrefix("\uFEFF"))
   val errors=PsiTreeUtil.findChildrenOfType(parsed,PsiErrorElement::class.java)
   check(errors.isEmpty()) { file.path+": "+errors.joinToString { it.errorDescription } }
   count++
  }
  println("KOTLIN_PSI_SYNTAX_OK="+count+"; NO_ANDROID_COMPOSE_TYPECHECK")
 } finally { Disposer.dispose(disposable) }
}
'''


def main():
    import argparse
    global ROOT, DEPS
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=ROOT)
    parser.add_argument('--deps', required=True, type=Path)
    args=parser.parse_args()
    ROOT=args.root.resolve(); DEPS=args.deps.resolve()
    cp=os.pathsep.join(str(p) for p in sorted(DEPS.glob('*.jar')))
    with tempfile.TemporaryDirectory(prefix='justin-kotlin-syntax-') as folder:
        path=Path(folder)/'Syntax.kt'; path.write_text(SOURCE)
        jar=Path(folder)/'syntax.jar'
        subprocess.run(['java','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-nowarn',
            '-classpath',cp,'-jvm-target','21','-d',str(jar),str(path)],check=True)
        subprocess.run(['java','-Djava.awt.headless=true','-cp',str(jar)+os.pathsep+cp,'SyntaxKt',str(ROOT/'app/src')],check=True)


if __name__=='__main__': main()
