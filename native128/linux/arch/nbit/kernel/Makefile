# SPDX-License-Identifier: GPL-2.0-only
obj-y += head.o early.o irq.o vector.o timer.o
targets += abi.o layout.o console_test.o setup_test.o

quiet_cmd_nbit_asm = AS      $@
      cmd_nbit_asm = java -jar "$(NBIT_JAR)" obj128 $< $@.tmp && mv $@.tmp $@

$(obj)/%.o: $(src)/%.vasm $(NBIT_JAR) FORCE
	$(call if_changed,nbit_asm)
