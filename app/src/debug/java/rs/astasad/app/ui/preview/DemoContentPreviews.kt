package rs.astasad.app.ui.preview

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import rs.astasad.app.R
import rs.astasad.app.data.demo.DemoData
import rs.astasad.app.features.activities.ActivitiesScreen
import rs.astasad.app.features.activities.ActivityFeedItem
import rs.astasad.app.features.activities.ActivityFeedState
import rs.astasad.app.features.activities.ActivitySchoolOption
import rs.astasad.app.ui.components.AstaAppScaffold
import rs.astasad.app.ui.components.AstaCard
import rs.astasad.app.ui.components.AstaPlaceholderContent
import rs.astasad.app.ui.theme.AstaDimens
import rs.astasad.app.ui.theme.AstaTheme

@Preview(name = "Demo activities", showBackground = true, widthDp = 360)
@Composable
private fun DemoActivitiesPreview() {
    AstaTheme {
        AstaAppScaffold(title = stringResource(R.string.nav_activities), bottomBar = {}) { modifier ->
            Column(modifier) {
                Text(
                    stringResource(R.string.demo_preview_read_only),
                    modifier = Modifier.padding(horizontal = AstaDimens.screenPadding),
                    style = MaterialTheme.typography.bodySmall
                )
                val items = DemoData.publishedActivities.map { activity ->
                    ActivityFeedItem(activity, DemoData.schools.first { it.id == activity.schoolId }.name)
                }
                val schools = DemoData.schools.map { ActivitySchoolOption(it.id, it.name) }
                ActivitiesScreen(
                    ActivityFeedState(schoolOptions = schools, items = items, isLoading = false),
                    onRetry = {}, onFiltersChange = {}, onLoadMore = {}
                )
            }
        }
    }
}

@Preview(name = "Demo forum", showBackground = true, widthDp = 360)
@Composable
private fun DemoForumPreview() {
    AstaTheme {
        AstaPlaceholderContent(
            title = stringResource(R.string.nav_forum),
            description = stringResource(R.string.demo_preview_read_only)
        ) {
            DemoData.publishedQuestions.asReversed().take(2).forEach { question ->
                val author = DemoData.users.first { it.id == question.authorId }
                val answerCount = DemoData.visibleAnswers.count { it.questionId == question.id }
                AstaCard(modifier = Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(AstaDimens.textSpacing)) {
                        Text(question.title, style = MaterialTheme.typography.titleMedium)
                        Text(question.body, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            stringResource(R.string.demo_preview_question_details, author.displayName, answerCount),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
    }
}
