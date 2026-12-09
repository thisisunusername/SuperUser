# SuperUser kernel module (GKI-compatible out-of-tree build)
#
# Inside a kernel tree:
#   make -C <kernel> M=<this dir> modules
#
# Standalone convenience target (uses KDIR):
#   make KDIR=/path/to/kernel/build

obj-m += superuser.o

CURDIR := $(shell pwd)
KDIR ?= /lib/modules/$(shell uname -r)/build

all:
	$(MAKE) -C $(KDIR) M=$(CURDIR) modules

clean:
	$(MAKE) -C $(KDIR) M=$(CURDIR) clean

.PHONY: all clean