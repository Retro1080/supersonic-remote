LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := hdmi-test
LOCAL_MODULE_TAGS := optional
LOCAL_SRC_FILES := hdmi_test.c
LOCAL_CFLAGS := -std=gnu99 -O2 -Wall -Wextra
LOCAL_MODULE_PATH := $(TARGET_OUT_OPTIONAL_EXECUTABLES)
include $(BUILD_EXECUTABLE)
