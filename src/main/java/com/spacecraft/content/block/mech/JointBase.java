package com.spacecraft.content.block.mech;

import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.ship.joint.JointKind;

/** Base d'articulation (rotor, charnière, piston), à l'une ou l'autre taille ({@link JointBaseBlock}, {@link LargePistonBlock}). */
public interface JointBase {
	JointKind kind();

	default BlockDefinitions.JointDefinition definition() {
		return BlockDefinitions.joint(kind());
	}
}
