//go:build !windows

package main

import "fmt"

const javaName = "java"

func say(msg string) { fmt.Println(msg) }
