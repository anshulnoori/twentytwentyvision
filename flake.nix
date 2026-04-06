{
  description = "Java, Kotlin, and Rust development environment";

  inputs = {
    nixpkgs.url = "github:nixos/nixpkgs/nixos-unstable";
    flake-parts.url = "github:hercules-ci/flake-parts";
  };

  outputs = inputs @ {flake-parts, ...}:
    flake-parts.lib.mkFlake {inherit inputs;} {
      systems = ["x86_64-linux" "aarch64-linux" "aarch64-darwin" "x86_64-darwin"];

      perSystem = {pkgs, ...}: let
        java = pkgs.jdk25;
        kotlin = pkgs.kotlin.override {jre = java;};
      in {
        devShells.default = pkgs.mkShell {
          packages = with pkgs; [
            nodejs_24
            bun
            java
            kotlin
            gradle_9
            mvnd
            jbang
            jdt-language-server
            kotlin-language-server
            google-java-format
            ktlint
            rustc
            cargo
            rust-analyzer
            bacon
            rustfmt
            clippy
            just
          ];

          env = {
            JAVA_HOME = "${java}";
            RUST_SRC_PATH = "${pkgs.rustPlatform.rustLibSrc}";
          };
        };
      };
    };
}
