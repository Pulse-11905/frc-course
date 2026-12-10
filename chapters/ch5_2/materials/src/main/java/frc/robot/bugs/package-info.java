/**
 * Chapter 5.2 (Find the bug): three short excerpts of real robot code from FRC 6328 Mechanical
 * Advantage, each pinned to the public commit where it had a bug that the team later fixed. The
 * code is kept as written; only what doesn't matter for the bug was cut (other fields, logging,
 * hardware), and the team's inputs were turned into parameters so it runs on a laptop. The course
 * runs on WPILib 2027, so the excerpts use its names ({@code org.wpilib.*}, and in RobotState
 * {@code b.minus(a).log()} / {@code pose.plus(twist.exp())} for 2026's {@code a.log(b)} / {@code
 * pose.exp(twist)}, and in TurnLimit {@code MathUtil.lerp(a, b, Math.clamp(t, 0.0, 1.0))} for
 * 2026's clamping {@code MathUtil.interpolate(a, b, t)}); the logic, and the bug, are the team's.
 *
 * <ul>
 *   <li>{@link frc.robot.bugs.HopperDepth}: <a
 *       href="https://github.com/Mechanical-Advantage/RobotCode2026Public/blob/9e5ad6757d9b0a29c8ba768a2db8ef224f88c179/src/main/java/org/littletonrobotics/frc2026/subsystems/hopper/Hopper.java#L82-L88">RobotCode2026Public
 *       Hopper.java L82-L88</a>, Copyright (c) 2025-2026 Littleton Robotics.
 *   <li>{@link frc.robot.bugs.TurnLimit}: <a
 *       href="https://github.com/Mechanical-Advantage/RobotCode2023/blob/99e302d849ee7e9c9e75041a7bc8e7c31af57be2/src/main/java/org/littletonrobotics/frc2023/commands/DriveWithJoysticks.java#L127-L148">RobotCode2023
 *       DriveWithJoysticks.java L127-L148</a>, Copyright (c) 2023 FRC 6328.
 *   <li>{@link frc.robot.bugs.RobotState}: <a
 *       href="https://github.com/Mechanical-Advantage/RobotCode2025Public/blob/974e7033ef66ef02a598d95526b07849e19c8f8f/src/main/java/org/littletonrobotics/frc2025/RobotState.java#L110-L136">RobotCode2025Public
 *       RobotState.java L110-L136</a>, Copyright (c) 2025 FRC 6328.
 * </ul>
 *
 * <p>All three repositories are under the MIT License:
 *
 * <p>Permission is hereby granted, free of charge, to any person obtaining a copy of this software
 * and associated documentation files (the "Software"), to deal in the Software without restriction,
 * including without limitation the rights to use, copy, modify, merge, publish, distribute,
 * sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * <p>The above copyright notice and this permission notice shall be included in all copies or
 * substantial portions of the Software.
 *
 * <p>THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING
 * BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM,
 * DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */
package frc.robot.bugs;
