#!/usr/bin/env bash

set -euo pipefail

if [[ $# -ne 2 ]]; then
  echo "usage: $0 <maven-repository> <version>" >&2
  exit 2
fi

repository=$1
version=$2
group_path="com/github/Merpyzf/ComposeStreamingMarkdown"
temporary_directory=$(mktemp -d)
trap 'rm -rf "$temporary_directory"' EXIT

require_file() {
  local path=$1
  if [[ ! -f "$path" ]]; then
    echo "missing publication file: $path" >&2
    exit 1
  fi
}

require_text() {
  local path=$1
  local expected=$2
  if ! grep -Fq "$expected" "$path"; then
    echo "missing metadata '$expected' in $path" >&2
    exit 1
  fi
}

verify_pom() {
  local module=$1
  local pom="$repository/$group_path/$module/$version/$module-$version.pom"
  require_file "$pom"
  require_text "$pom" "<groupId>com.github.Merpyzf.ComposeStreamingMarkdown</groupId>"
  require_text "$pom" "<artifactId>$module</artifactId>"
  require_text "$pom" "<version>$version</version>"
  require_text "$pom" "<name>The Apache License, Version 2.0</name>"
  require_text "$pom" "<connection>scm:git:https://github.com/Merpyzf/ComposeStreamingMarkdown.git</connection>"
}

verify_internal_dependency() {
  local module=$1
  local dependency=$2
  local scope=$3
  local pom="$repository/$group_path/$module/$version/$module-$version.pom"
  if ! awk \
    -v expected_artifact="$dependency" \
    -v expected_group="com.github.Merpyzf.ComposeStreamingMarkdown" \
    -v expected_version="$version" \
    -v expected_scope="$scope" '
      /<dependency>/ {
        dependency_block = ""
        inside_dependency = 1
      }
      inside_dependency {
        dependency_block = dependency_block $0 "\n"
      }
      /<\/dependency>/ && inside_dependency {
        if (index(dependency_block, "<artifactId>" expected_artifact "</artifactId>") > 0) {
          found = 1
          valid = index(dependency_block, "<groupId>" expected_group "</groupId>") > 0 &&
            index(dependency_block, "<version>" expected_version "</version>") > 0 &&
            index(dependency_block, "<scope>" expected_scope "</scope>") > 0
        }
        inside_dependency = 0
      }
      END {
        exit !(found && valid)
      }
    ' "$pom"; then
    echo "invalid dependency $dependency in $pom" >&2
    exit 1
  fi
}

verify_class_major() {
  local classpath=$1
  local class_name=$2
  local expected=$3
  local actual
  actual=$(javap -verbose -classpath "$classpath" "$class_name" | awk '/major version/ { print $3; exit }')
  if [[ "$actual" != "$expected" ]]; then
    echo "unexpected class major for $class_name: expected $expected, got $actual" >&2
    exit 1
  fi
}

verify_jvm_module() {
  local module=$1
  local class_name=$2
  local directory="$repository/$group_path/$module/$version"
  local jar="$directory/$module-$version.jar"
  require_file "$jar"
  require_file "$directory/$module-$version-sources.jar"
  require_file "$directory/$module-$version.module"
  verify_pom "$module"
  verify_class_major "$jar" "$class_name" 61
}

verify_android_module() {
  local module=$1
  local class_name=$2
  local directory="$repository/$group_path/$module/$version"
  local aar="$directory/$module-$version.aar"
  local classes="$temporary_directory/$module-classes.jar"
  require_file "$aar"
  require_file "$directory/$module-$version-sources.jar"
  require_file "$directory/$module-$version.module"
  verify_pom "$module"
  unzip -p "$aar" META-INF/com/android/build/gradle/aar-metadata.properties |
    grep -Fq "minCompileSdk=37"
  unzip -p "$aar" classes.jar > "$classes"
  verify_class_major "$classes" "$class_name" 55
}

verify_jvm_module "markdown-core" "com.zhijian.composestreamingmarkdown.core.MarkdownDocument"
verify_jvm_module "markdown-parser-extensions" "com.zhijian.composestreamingmarkdown.parser.extensions.MarkdownMathScanner"
verify_jvm_module "markdown-parser-jetbrains" "com.zhijian.composestreamingmarkdown.parser.JetBrainsMarkdownParserFactory"
verify_jvm_module "markdown-parser-commonmark" "com.zhijian.composestreamingmarkdown.parser.commonmark.CommonMarkMarkdownParserFactory"

verify_android_module "markdown-compose" "com.zhijian.composestreamingmarkdown.compose.MarkdownDocumentViewKt"
verify_android_module "markdown-image-coil" "com.zhijian.composestreamingmarkdown.image.coil.CoilMarkdownImageLoader"
verify_android_module "markdown-math-katex" "com.zhijian.composestreamingmarkdown.math.katex.KaTeXMarkdownMathRenderer"

verify_internal_dependency "markdown-parser-extensions" "markdown-core" "compile"
verify_internal_dependency "markdown-parser-jetbrains" "markdown-core" "compile"
verify_internal_dependency "markdown-parser-jetbrains" "markdown-parser-extensions" "runtime"
verify_internal_dependency "markdown-parser-commonmark" "markdown-core" "compile"
verify_internal_dependency "markdown-parser-commonmark" "markdown-parser-extensions" "runtime"
verify_internal_dependency "markdown-compose" "markdown-core" "compile"
verify_internal_dependency "markdown-image-coil" "markdown-compose" "compile"
verify_internal_dependency "markdown-math-katex" "markdown-compose" "compile"

echo "verified seven ComposeStreamingMarkdown publications at version $version"
