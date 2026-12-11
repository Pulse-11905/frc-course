package frc.robot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import frc.robot.subsystems.vision.FieldTags;
import frc.robot.subsystems.vision.VisionConstants;
import frccourse.world.RobotSpec;
import frccourse.world.vision.CourseField;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.wpilib.fields.Field;

/**
 * The given field and camera names must match the course robot and field (robot-spec.yml, the
 * course world's tag layout). Given by the course.
 */
class VisionSpecTest {
  private final RobotSpec spec = RobotSpec.course();

  @Test
  void deployedTagsMatchTheCourseField() {
    Field deployed = FieldTags.load(Path.of("src", "main", "deploy", "course-field-tags.json"));
    Field course = CourseField.tags();
    assertEquals(course.getTags().size(), deployed.getTags().size());
    for (var tag : course.getTags()) {
      var mine = deployed.getTagPose(tag.getID());
      assertTrue(mine.isPresent(), "tag " + tag.getID());
      assertEquals(0.0, mine.get().minus(tag.getPose()).getTranslation().getNorm(), 1e-9);
    }
  }

  @Test
  void fieldAndCamerasMatchTheSpec() {
    assertEquals(spec.num("field.lengthM"), FieldTags.FIELD_LENGTH_M, 1e-9);
    assertEquals(spec.num("field.widthM"), FieldTags.FIELD_WIDTH_M, 1e-9);
    assertEquals(CourseField.camera(spec, "front").name(), VisionConstants.FRONT_NAME);
    assertEquals(CourseField.camera(spec, "back").name(), VisionConstants.BACK_NAME);
  }
}
