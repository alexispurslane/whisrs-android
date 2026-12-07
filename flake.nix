{
  description = "Whisrs Android voice subtype IME for OpenAI Realtime transcription over Tailscale";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/619c39f6eac5d1ed6b8f073a9414baf7034b2356";
  };

  outputs = { self, nixpkgs }:
    let
      systems = [ "x86_64-linux" "aarch64-linux" "aarch64-darwin" ];
      forAllSystems = nixpkgs.lib.genAttrs systems;

      # Single authoritative Android build toolchain shared by the local devShell
      # and downstream Nix flakes (such as dotfiles.nix deploy-pixel).
      mkToolchain = pkgs:
        let
          android = (pkgs.androidenv.override { licenseAccepted = true; }).composeAndroidPackages {
            platformVersions = [ "36" ];
            buildToolsVersions = [ "37.0.0" ];
            includeEmulator = false;
            includeSystemImages = false;
          };
          androidSdk = "${android.androidsdk}/libexec/android-sdk";
        in
        {
          jdk = pkgs.jdk21_headless;
          gradle = pkgs.gradle;
          androidsdk = android.androidsdk;
          inherit androidSdk;
          aapt2Path = "${androidSdk}/build-tools/37.0.0/aapt2";
        };
    in
    {
      lib = { inherit mkToolchain; };

      devShells = forAllSystems (system:
        let
          pkgs = import nixpkgs {
            inherit system;
            config = {
              allowUnfree = true;
              android_sdk.accept_license = true;
            };
          };
          tc = mkToolchain pkgs;
        in
        {
          default = pkgs.mkShell {
            packages = [
              tc.jdk
              tc.gradle
              tc.androidsdk
            ];

            JAVA_HOME = tc.jdk.home;
            ANDROID_HOME = tc.androidSdk;
            ANDROID_SDK_ROOT = tc.androidSdk;

            # NixOS cannot execute Maven-downloaded dynamically linked aapt2 binaries;
            # point AGP at the Nix-packaged build-tools aapt2 via Gradle project property.
            shellHook = ''
              export GRADLE_OPTS="''${GRADLE_OPTS:-} -Dorg.gradle.project.android.aapt2FromMavenOverride=${tc.aapt2Path}"
              export AAPT2_PATH="${tc.aapt2Path}"
            '';
          };
        });
    };
}
