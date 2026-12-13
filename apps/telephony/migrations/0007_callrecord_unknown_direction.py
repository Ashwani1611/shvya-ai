from django.db import migrations, models


class Migration(migrations.Migration):
    dependencies = [("telephony", "0006_callrecording")]
    operations = [
        migrations.AlterField(
            model_name="callrecord",
            name="direction",
            field=models.CharField(
                choices=[("incoming", "Incoming"), ("outgoing", "Outgoing"), ("unknown", "Unknown")],
                max_length=16,
            ),
        ),
    ]
