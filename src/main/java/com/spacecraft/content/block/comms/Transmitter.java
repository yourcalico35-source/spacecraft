package com.spacecraft.content.block.comms;

import com.spacecraft.gps.TransmitterKind;

/**
 * Émetteur GPS, à l'une ou l'autre taille ({@link TransmitterBlock}, {@link LargeTransmitterBlock}). Le registre GPS et l'assemblage
 * reconnaissent un émetteur à cette interface : un bloc qui ne la porterait pas perdrait son entrée.
 */
public interface Transmitter {
	TransmitterKind kind();
}
