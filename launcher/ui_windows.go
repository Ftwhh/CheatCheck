package main

import (
	"syscall"
	"unsafe"
)

const javaName = "javaw.exe"

func say(msg string) {
	t, _ := syscall.UTF16PtrFromString(msg)
	h, _ := syscall.UTF16PtrFromString("CheatCheck")
	syscall.NewLazyDLL("user32.dll").NewProc("MessageBoxW").Call(0, uintptr(unsafe.Pointer(t)), uintptr(unsafe.Pointer(h)), 0x40)
}
