// CheatCheck.exe: holds the Windows app and starts it with the Java that Minecraft already installed.
package main

import (
	"bytes"
	_ "embed"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strings"
	"time"
)

//go:embed cheatcheck.jar
var jar []byte

// findJava lists Java programs, newest Minecraft runtimes first. Old Java 8 copies come last.
func findJava(exe string) []string {
	env := os.Getenv
	roots := []string{
		filepath.Join(env("LOCALAPPDATA"), "Packages", "Microsoft.4297127D64EC6_8wekyb3d8bbwe", "LocalCache", "Local", "runtime"),
		filepath.Join(env("ProgramFiles(x86)"), "Minecraft Launcher", "runtime"),
		filepath.Join(env("ProgramFiles"), "Minecraft Launcher", "runtime"),
		filepath.Join(env("APPDATA"), ".minecraft", "runtime"),
		filepath.Join(env("APPDATA"), "PrismLauncher", "java"),
		filepath.Join(env("APPDATA"), "ModrinthApp", "meta", "java_versions"),
		filepath.Join(env("APPDATA"), ".tlauncher"),
		filepath.Join(env("USERPROFILE"), "curseforge", "minecraft", "Install", "runtime"),
		filepath.Join(env("ProgramFiles"), "Java"),
		filepath.Join(env("ProgramFiles"), "Eclipse Adoptium"),
		filepath.Join(env("ProgramFiles"), "Microsoft"),
		env("JAVA_HOME"),
	}
	var found, old []string
	for _, root := range roots {
		if !filepath.IsAbs(root) {
			continue
		}
		var here []string
		for _, mid := range []string{"", "*", "*/*", "*/*/*", "*/*/*/*"} {
			m, _ := filepath.Glob(filepath.Join(root, filepath.FromSlash(mid), "bin", exe))
			here = append(here, m...)
		}
		sort.Sort(sort.Reverse(sort.StringSlice(here)))
		for _, p := range here {
			l := strings.ToLower(p)
			if strings.Contains(l, "legacy") || strings.Contains(l, "1.8") || strings.Contains(l, "jre8") || strings.Contains(l, "jre-8") {
				old = append(old, p)
			} else {
				found = append(found, p)
			}
		}
	}
	found = append(found, old...)
	if p, err := exec.LookPath(exe); err == nil {
		found = append(found, p)
	}
	return found
}

func main() {
	self, err := os.Executable()
	if err != nil {
		say("Could not start: " + err.Error())
		return
	}
	base, err := os.UserConfigDir()
	if err != nil {
		say("Could not find your settings folder.")
		return
	}
	dir := filepath.Join(base, "CheatCheck")
	file := filepath.Join(dir, "app.jar")
	if have, err := os.ReadFile(file); err != nil || !bytes.Equal(have, jar) {
		if err = os.MkdirAll(dir, 0o700); err == nil {
			err = os.WriteFile(file, jar, 0o600)
		}
		if err != nil {
			say("Could not update CheatCheck. If it is running, choose Quit from its icon near the clock, then try again.")
			return
		}
	}
	args := append([]string{"-Xmx256m", "-Djpackage.app-path=" + self, "-jar", file}, os.Args[1:]...)
	for _, java := range findJava(javaName) {
		c := exec.Command(java, args...)
		c.Dir = dir
		if c.Start() != nil {
			continue
		}
		done := make(chan error, 1)
		go func() { done <- c.Wait() }()
		select {
		case err := <-done:
			if err == nil {
				return
			}
			// This Java could not run the app. Try the next one.
		case <-time.After(5 * time.Second):
			return
		}
	}
	say("CheatCheck needs Java, and none was found that works.\n\nOpen Minecraft Java Edition once so it installs Java, or get Java from adoptium.net, then try again.")
}
