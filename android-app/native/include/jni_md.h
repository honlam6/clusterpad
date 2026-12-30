/* Minimal Android JNI machine-dependent definitions for freestanding cross-compilation. */
#ifndef _JNI_MD_H_
#define _JNI_MD_H_
#define JNIEXPORT __attribute__((visibility("default")))
#define JNIIMPORT
#define JNICALL
typedef int jint;
typedef long long jlong;
typedef signed char jbyte;
#endif
