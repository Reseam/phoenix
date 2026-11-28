gradle := "./gradlew --no-daemon -Dorg.gradle.jvmargs=-Xmx1536m"
key := justfile_directory() / "build/extractor-signing.key"

# Extracts the host bridge schema of a Discord build (an .apkm or split set) into the runtime.
schema apk:
    test -f "{{ key }}" || "$RESEAM_BIN" bundle keygen --out "{{ key }}"
    cd extractor && RESEAM_BUNDLE_KEY="{{ key }}" {{ gradle }} bundle
    rm -rf build/schema
    "$RESEAM_BIN" patch --bundle extractor/build/reseam/phoenix-extractor.reseam --trust "$("$RESEAM_BIN" bundle pubkey --key "{{ key }}")" \
        --preset none --enable app.reseam.phoenix.extractor.dumpPhoenixSchema --output-dir build/schema "{{ apk }}"
    unzip -p build/schema/base.apk assets/reseam-patches/phoenix-schema.json > runtime/host-schema.json

check:
    {{ gradle }} :runtime:test

release tag:
    {{ gradle }} :runtime:publishAllPublicationsToForgejoRepository -PphoenixVersion={{ tag }}
